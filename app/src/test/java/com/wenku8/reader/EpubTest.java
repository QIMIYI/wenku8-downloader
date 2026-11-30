package com.wenku8.reader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.wenku8.reader.model.Chapter;
import com.wenku8.reader.model.DownloadRecord;
import com.wenku8.reader.model.DownloadTask;
import com.wenku8.reader.util.EpubWriter;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * EPUB 打包与任务模型的自测：文件结构符合 epubcheck 的基本要求
 * （mimetype 第一且不压缩、container.xml、opf、ncx、nav、章节正文转义）。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class EpubTest {

    @Test
    public void epubHasRequiredStructure() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "epub-test-" + System.nanoTime());
        assertTrue(dir.mkdirs());

        List<File> chapters = new ArrayList<>();
        chapters.add(chapterFile(dir, 1, "第一章 起点", "这是第一段。\n第二段含特殊符号 <tag> & \"引号\"。"));
        chapters.add(chapterFile(dir, 2, "第二章 转折", "正文二。"));
        chapters.add(chapterFile(dir, 3, "第三章 终点", "正文三。"));

        // 假 PNG 封面（只验证识别为 png）
        File cover = new File(dir, "c.png");
        FileOutputStream cfos = new FileOutputStream(cover);
        cfos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3});
        cfos.close();

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        EpubWriter.write(bos, "book-1", "测试书 & 名字", "测试作者", chapters, cover);

        byte[] zip = bos.toByteArray();
        List<String> names = new ArrayList<>();
        String mimetype = null;
        int mimetypeMethod = -1;
        String firstEntry = null;
        String opf = null;
        String ch1 = null;

        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip));
        ZipEntry e;
        while ((e = zis.getNextEntry()) != null) {
            if (firstEntry == null) firstEntry = e.getName();
            names.add(e.getName());
            if ("mimetype".equals(e.getName())) {
                mimetypeMethod = e.getMethod();
                mimetype = readAll(zis);
            } else if ("OEBPS/content.opf".equals(e.getName())) {
                opf = readAll(zis);
            } else if ("OEBPS/text/chapter_0001.xhtml".equals(e.getName())) {
                ch1 = readAll(zis);
            }
            zis.closeEntry();
        }
        zis.close();

        assertEquals("mimetype 必须是第一个条目", "mimetype", firstEntry);
        assertEquals(ZipEntry.STORED, mimetypeMethod);
        assertEquals("application/epub+zip", mimetype);

        assertTrue(names.contains("META-INF/container.xml"));
        assertTrue(names.contains("OEBPS/content.opf"));
        assertTrue(names.contains("OEBPS/toc.ncx"));
        assertTrue(names.contains("OEBPS/nav.xhtml"));
        assertTrue(names.contains("OEBPS/cover.png"));
        assertTrue(names.contains("OEBPS/text/chapter_0003.xhtml"));

        assertNotNull(opf);
        assertTrue(opf.contains("<dc:title>测试书 &amp; 名字</dc:title>"));
        assertTrue(opf.contains("properties=\"cover-image\""));
        assertEquals(3, count(opf, "<itemref idref="));

        assertNotNull(ch1);
        assertTrue(ch1.contains("<h2>第一章 起点</h2>"));
        // 正文里的尖括号和 & 必须转义，否则 epub 打不开
        assertTrue(ch1.contains("&lt;tag&gt;"));
        assertTrue(ch1.contains("&amp;"));
        assertTrue(ch1.contains("<p>这是第一段。</p>"));
        assertTrue(ch1.contains("<p>第二段含特殊符号"));
    }

    @Test
    public void epubWithoutCoverStillValid() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "epub-nocover-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        List<File> chapters = new ArrayList<>();
        chapters.add(chapterFile(dir, 1, "仅一章", "正文"));

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        EpubWriter.write(bos, "b2", "无封面书", "", chapters, null);

        String opf = null;
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bos.toByteArray()));
        ZipEntry e;
        while ((e = zis.getNextEntry()) != null) {
            if ("OEBPS/content.opf".equals(e.getName())) opf = readAll(zis);
            if (e.getName().startsWith("OEBPS/cover")) throw new AssertionError("不应该有封面");
            zis.closeEntry();
        }
        zis.close();
        assertNotNull(opf);
        assertTrue(opf.contains("<dc:title>无封面书</dc:title>"));
    }

    // ---------------------------------------------------------------- 任务

    @Test
    public void taskJsonRoundTripKeepsEpubAndCover() {
        DownloadTask t = new DownloadTask();
        t.id = "dl_9";
        t.title = "某书";
        t.author = "作者";
        t.dir = "content://tree/x";
        t.epub = true;
        t.cover = "https://img.wenku8.com/image/1/1071/1071s.jpg";
        t.totalAll = 38;
        t.chapters.add(new Chapter("第一章", "https://a/1.htm", 0));
        t.chapters.add(new Chapter("第二章", "https://a/2.htm", 1));

        DownloadTask back = DownloadTask.parse(t.toJson().toString());
        assertEquals("dl_9", back.id);
        assertTrue(back.epub);
        assertEquals(t.cover, back.cover);
        assertEquals(38, back.totalAll);
        assertEquals(2, back.chapters.size());
        assertEquals(1, back.chapters.get(1).index);
        assertEquals("content://tree/x", back.dir);
    }

    @Test
    public void retryTaskOnlyCoversFailedChapters() {
        DownloadRecord r = new DownloadRecord();
        r.id = "dl_5";
        r.title = "书";
        r.dirUri = "content://tree/y";
        r.merge = true;
        r.epub = true;
        r.fileUri = "content://tree/y/书.epub";
        r.fileName = "书.epub";
        r.total = 20;
        r.done = 17;
        r.failed = new ArrayList<>(Arrays.asList(
                new Chapter("第十八章", "u18", 17),
                new Chapter("第十九章", "u19", 18),
                new Chapter("第二十章", "u20", 19)));

        List<Chapter> bad = r.retryChapters();
        DownloadTask t = DownloadTask.retryOf(r, bad);

        assertEquals(r.id, t.id);
        assertTrue(t.retry);
        assertTrue(t.epub);
        assertEquals(20, t.totalAll);
        // 已下好 17 章，进度从 17 继续
        assertEquals(17, t.doneBase);
        assertEquals(3, t.chapters.size());
        assertEquals(17, t.chapters.get(0).index);
        // EPUB 不走 TXT 追加
        assertEquals("", t.appendTo);
    }

    @Test
    public void retryTaskKeepsCoverForEpub() {
        DownloadRecord r = new DownloadRecord();
        r.id = "dl_7";
        r.title = "书";
        r.dirUri = "content://tree/w";
        r.epub = true;
        r.cover = "https://img.wenku8.com/image/2/2345/2345s.jpg";
        r.total = 5;
        r.failed = new ArrayList<>(Arrays.asList(new Chapter("第三章", "u3", 2)));

        DownloadRecord back = DownloadRecord.fromJson(r.toJson());
        assertEquals(r.cover, back.cover);

        DownloadTask t = DownloadTask.retryOf(back, back.retryChapters());
        assertEquals(r.cover, t.cover);
    }

    @Test
    public void retryTaskForTxtAppendsToOriginalFile() {
        DownloadRecord r = new DownloadRecord();
        r.id = "dl_6";
        r.title = "书";
        r.dirUri = "content://tree/z";
        r.merge = true;
        r.epub = false;
        r.fileUri = "content://tree/z/书.txt";
        r.fileName = "书.txt";
        r.total = 10;
        r.done = 8;
        r.failed = new ArrayList<>(Arrays.asList(new Chapter("第九章", "u9", 8)));

        DownloadTask t = DownloadTask.retryOf(r, r.retryChapters());
        assertEquals("content://tree/z/书.txt", t.appendTo);
        assertEquals("书.txt", t.appendName);
        assertEquals(9, t.doneBase);
    }

    @Test
    public void epubEmbedsIllustrationsInOrder() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "epub-img-" + System.nanoTime());
        assertTrue(dir.mkdirs());

        List<File> chapters = new ArrayList<>();
        chapters.add(chapterFile(dir, 1, "第一章 插图",
                "开头正文。\n[插图]\n两图之间。\n[插图]\n结尾正文。"));

        // 一张 JPEG、一张 PNG，只给文件头，验证按魔数识别格式
        File jpg = new File(dir, "a.dat");
        FileOutputStream jf = new FileOutputStream(jpg);
        jf.write(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3, 4});
        jf.close();

        File png = new File(dir, "b.dat");
        FileOutputStream pf = new FileOutputStream(png);
        pf.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0});
        pf.close();

        List<List<File>> images = new ArrayList<>();
        images.add(Arrays.asList(jpg, png));

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        EpubWriter.write(bos, "dl_9", "插图测试", "作者", chapters, null, images);

        java.util.Map<String, String> zip = unzip(bos.toByteArray());
        assertTrue("插图应作为独立条目写入", zip.containsKey("OEBPS/images/c1_1.jpg"));
        assertTrue("png 要按魔数识别，不能跟着后缀走", zip.containsKey("OEBPS/images/c1_2.png"));

        String opf = zip.get("OEBPS/content.opf");
        assertTrue(opf.contains("media-type=\"image/jpeg\""));
        assertTrue(opf.contains("media-type=\"image/png\""));

        String xhtml = zip.get("OEBPS/text/chapter_0001.xhtml");
        assertTrue("占位应替换成真实图片标签", xhtml.contains("src=\"../images/c1_1.jpg\""));
        assertTrue(xhtml.contains("src=\"../images/c1_2.png\""));
        assertTrue("顺序不能反", xhtml.indexOf("c1_1.jpg") < xhtml.indexOf("c1_2.png"));
        assertTrue("不该再有裸露占位", !xhtml.contains("[插图]"));
    }

    @Test
    public void missingIllustrationIsSkipped() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "epub-noimg-" + System.nanoTime());
        assertTrue(dir.mkdirs());
        List<File> chapters = new ArrayList<>();
        chapters.add(chapterFile(dir, 1, "第一章", "只有占位。\n[插图]\n后续正文。"));

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        EpubWriter.write(bos, "dl_10", "无图", "", chapters, null, null);

        String xhtml = unzip(bos.toByteArray()).get("OEBPS/text/chapter_0001.xhtml");
        assertTrue("图没下到就直接跳过，不留占位", !xhtml.contains("［插图］") && !xhtml.contains("[插图]"));
        assertTrue("不能伪造图片标签", !xhtml.contains("<img"));
        assertTrue("正文本身不能丢", xhtml.contains("后续正文"));
    }

    private File chapterFile(File dir, int n, String title, String body) throws Exception {
        File f = new File(dir, String.format("%05d.txt", n));
        FileOutputStream fos = new FileOutputStream(f);
        fos.write((title + "\n\n" + body).getBytes("UTF-8"));
        fos.close();
        return f;
    }

    /** 把整包读成 文件名 -> 文本，方便断言结构和正文 */
    private static java.util.Map<String, String> unzip(byte[] data) throws Exception {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(data));
        try {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                out.put(e.getName(), readAll(zis));
            }
        } finally {
            zis.close();
        }
        return out;
    }

    private static String readAll(ZipInputStream zis) throws Exception {        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = zis.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), "UTF-8");
    }

    private static int count(String s, String sub) {
        int n = 0, i = 0;
        while ((i = s.indexOf(sub, i)) >= 0) {
            n++;
            i += sub.length();
        }
        return n;
    }
}
