package com.wenku8.reader.util;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 把已经下载好的章节打包成标准 EPUB（EPUB 3 + NCX 兼容）。
 *
 * <p>每个章节文件的第一行是章节标题，其余是正文纯文本；
 * 打包时按行拆段落并做 XML 转义，所以正文里出现 &lt; &amp; 也不会破坏文件。
 * 不依赖 Android API，方便直接在 JVM 里做结构校验。
 */
public final class EpubWriter {

    private EpubWriter() {
    }

    public static void write(OutputStream out, String bookId, String title, String author,
                             List<File> chapterFiles, File coverFile) throws IOException {
        write(out, bookId, title, author, chapterFiles, coverFile, null);
    }

    /**
     * @param chapterImages 与 chapterFiles 一一对应，每章若干张插图（可为 null）
     */
    public static void write(OutputStream out, String bookId, String title, String author,
                             List<File> chapterFiles, File coverFile,
                             List<List<File>> chapterImages) throws IOException {
        List<File> files = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        List<List<File>> images = new ArrayList<>();
        for (int i = 0; i < chapterFiles.size(); i++) {
            File f = chapterFiles.get(i);
            if (f == null || !f.isFile() || f.length() == 0) continue;
            files.add(f);
            titles.add(firstLine(f));
            List<File> imgs = new ArrayList<>();
            if (chapterImages != null && i < chapterImages.size() && chapterImages.get(i) != null) {
                for (File im : chapterImages.get(i)) {
                    if (im != null && im.isFile() && im.length() > 0) imgs.add(im);
                }
            }
            images.add(imgs);
        }
        if (files.isEmpty()) throw new IOException("没有可打包的章节");

        String uid = "wenku8-" + (bookId == null || bookId.length() == 0 ? "book" : safeId(bookId));
        String bookTitle = title == null || title.length() == 0 ? "未命名" : title;
        String bookAuthor = author == null ? "" : author;
        boolean hasCover = coverFile != null && coverFile.isFile() && coverFile.length() > 0;
        String coverName = hasCover ? ("cover" + (isPng(coverFile) ? ".png" : ".jpg")) : null;
        String coverType = hasCover ? (isPng(coverFile) ? "image/png" : "image/jpeg") : null;

        ZipOutputStream zos = new ZipOutputStream(out);
        zos.setLevel(9);

        // 1. mimetype 必须是第一个条目且不压缩
        writeStored(zos, "mimetype", "application/epub+zip".getBytes("UTF-8"));

        // 2. META-INF/container.xml
        writeEntry(zos, "META-INF/container.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n"
                        + "  <rootfiles>\n"
                        + "    <rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/>\n"
                        + "  </rootfiles>\n"
                        + "</container>\n");

        // 3. 样式
        writeEntry(zos, "OEBPS/style.css",
                "body{margin:0 1em;line-height:1.75;font-size:1em;}\n"
                        + "h2{font-size:1.15em;margin:1.2em 0 0.8em;line-height:1.4;}\n"
                        + "p{text-indent:2em;margin:0.55em 0;}\n"
                        + ".cover{text-align:center;margin:1em 0;}\n"
                        + ".cover img{max-width:100%;}\n"
                        + ".illus{text-align:center;margin:1.2em 0;}\n"
                        + ".illus img{max-width:100%;height:auto;}\n"
                        + ".illus-none{text-align:center;color:#888;font-size:0.9em;}\n");

        // 4. 封面
        if (hasCover) {
            zos.putNextEntry(new ZipEntry("OEBPS/" + coverName));
            copy(coverFile, zos);
            zos.closeEntry();
        }

        // 4.1 插图：按章分目录存放，顺序与正文里的 [插图] 占位一致
        List<List<String>> imgPaths = new ArrayList<>();
        List<List<String>> imgMimes = new ArrayList<>();
        for (int i = 0; i < images.size(); i++) {
            List<String> paths = new ArrayList<>();
            List<String> mimes = new ArrayList<>();
            for (int j = 0; j < images.get(i).size(); j++) {
                File f = images.get(i).get(j);
                String ext = imageExt(f);
                if (ext.length() == 0) continue;
                String p = "images/c" + (i + 1) + "_" + (j + 1) + "." + ext;
                paths.add(p);
                mimes.add(mimeOf(ext));
                zos.putNextEntry(new ZipEntry("OEBPS/" + p));
                copy(f, zos);
                zos.closeEntry();
            }
            imgPaths.add(paths);
            imgMimes.add(mimes);
        }

        // 5. content.opf
        StringBuilder opf = new StringBuilder();
        opf.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bookid\">\n")
                .append("  <metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
                .append("    <dc:identifier id=\"bookid\">").append(esc(uid)).append("</dc:identifier>\n")
                .append("    <dc:title>").append(esc(bookTitle)).append("</dc:title>\n")
                .append("    <dc:language>zh-CN</dc:language>\n");
        if (bookAuthor.length() > 0) {
            opf.append("    <dc:creator>").append(esc(bookAuthor)).append("</dc:creator>\n");
        }
        opf.append("    <dc:source>wenku8</dc:source>\n")
                .append(hasCover ? "    <meta name=\"cover\" content=\"cover-image\"/>\n" : "")
                .append("    <meta property=\"dcterms:modified\">")
                .append(nowStamp()).append("</meta>\n")
                .append("  </metadata>\n")
                .append("  <manifest>\n")
                .append("    <item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
                .append("    <item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")
                .append("    <item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n");
        if (hasCover) {
            opf.append("    <item id=\"cover-image\" href=\"").append(coverName)
                    .append("\" media-type=\"").append(coverType).append("\" properties=\"cover-image\"/>\n");
        }
        for (int i = 0; i < files.size(); i++) {
            opf.append("    <item id=\"c").append(i + 1).append("\" href=\"text/chapter_")
                    .append(pad(i + 1)).append(".xhtml\" media-type=\"application/xhtml+xml\"/>\n");
        }
        for (int i = 0; i < imgPaths.size(); i++) {
            for (int j = 0; j < imgPaths.get(i).size(); j++) {
                opf.append("    <item id=\"i").append(i + 1).append("_").append(j + 1)
                        .append("\" href=\"").append(imgPaths.get(i).get(j))
                        .append("\" media-type=\"").append(imgMimes.get(i).get(j)).append("\"/>\n");
            }
        }
        opf.append("  </manifest>\n  <spine toc=\"ncx\">\n");
        for (int i = 0; i < files.size(); i++) {
            opf.append("    <itemref idref=\"c").append(i + 1).append("\"/>\n");
        }
        opf.append("  </spine>\n</package>\n");
        writeEntry(zos, "OEBPS/content.opf", opf.toString());

        // 6. toc.ncx（老阅读器兼容）
        StringBuilder ncx = new StringBuilder();
        ncx.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n")
                .append("  <head><meta name=\"dtb:uid\" content=\"").append(esc(uid)).append("\"/></head>\n")
                .append("  <docTitle><text>").append(esc(bookTitle)).append("</text></docTitle>\n")
                .append("  <navMap>\n");
        for (int i = 0; i < titles.size(); i++) {
            ncx.append("    <navPoint id=\"np").append(i + 1).append("\" playOrder=\"").append(i + 1).append("\">\n")
                    .append("      <navLabel><text>").append(esc(titles.get(i))).append("</text></navLabel>\n")
                    .append("      <content src=\"text/chapter_").append(pad(i + 1)).append(".xhtml\"/>\n")
                    .append("    </navPoint>\n");
        }
        ncx.append("  </navMap>\n</ncx>\n");
        writeEntry(zos, "OEBPS/toc.ncx", ncx.toString());

        // 7. nav.xhtml（EPUB 3 目录）
        StringBuilder nav = new StringBuilder();
        nav.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<!DOCTYPE html>\n")
                .append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" lang=\"zh-CN\">\n")
                .append("<head><meta charset=\"utf-8\"/><title>目录</title>")
                .append("<link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/></head>\n")
                .append("<body><nav epub:type=\"toc\" id=\"toc\"><h2>目录</h2><ol>\n");
        for (int i = 0; i < titles.size(); i++) {
            nav.append("  <li><a href=\"text/chapter_").append(pad(i + 1)).append(".xhtml\">")
                    .append(esc(titles.get(i))).append("</a></li>\n");
        }
        nav.append("</ol></nav></body></html>\n");
        writeEntry(zos, "OEBPS/nav.xhtml", nav.toString());

        // 8. 章节正文
        for (int i = 0; i < files.size(); i++) {
            String name = "OEBPS/text/chapter_" + pad(i + 1) + ".xhtml";
            zos.putNextEntry(new ZipEntry(name));
            writeChapter(zos, titles.get(i), files.get(i), imgPaths.get(i));
            zos.closeEntry();
        }

        zos.finish();
        zos.flush();
        // 不关 zos：底层 OutputStream 由调用方负责
    }

    /** 章节文件：第一行标题，其余正文；按行拆成段落，[插图] 占位换成图片 */
    private static void writeChapter(ZipOutputStream zos, String title, File file,
                                     List<String> images) throws IOException {
        byte[] head = ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE html>\n"
                + "<html xmlns=\"http://www.w3.org/1999/xhtml\" lang=\"zh-CN\">\n"
                + "<head><meta charset=\"utf-8\"/><title>" + esc(title) + "</title>"
                + "<link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/></head>\n"
                + "<body>\n<h2>" + esc(title) + "</h2>\n").getBytes("UTF-8");
        zos.write(head);

        int idx = 0;
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"));
        try {
            r.readLine();   // 跳过标题行
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.length() == 0) continue;
                if (t.equals("[插图]")) {
                    if (images != null && idx < images.size()) {
                        zos.write(("<div class=\"illus\"><img src=\"../" + images.get(idx)
                                + "\" alt=\"插图\"/></div>\n").getBytes("UTF-8"));
                        idx++;
                    } else {
                        // 图片没下到，留个可见的占位，不伪造空白
                        zos.write("<p class=\"illus-none\">［插图］</p>\n".getBytes("UTF-8"));
                    }
                    continue;
                }
                zos.write(("<p>" + esc(t) + "</p>\n").getBytes("UTF-8"));
            }
        } finally {
            r.close();
        }
        zos.write("</body>\n</html>\n".getBytes("UTF-8"));
    }

    private static String firstLine(File f) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String s = r.readLine();
            if (s == null) return "未命名章节";
            s = s.trim();
            return s.length() == 0 ? "未命名章节" : s;
        } catch (Exception e) {
            return "未命名章节";
        } finally {
            if (r != null) try {
                r.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void writeEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes("UTF-8"));
        zos.closeEntry();
    }

    private static void writeStored(ZipOutputStream zos, String name, byte[] data) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(data);
        ZipEntry e = new ZipEntry(name);
        e.setMethod(ZipEntry.STORED);
        e.setSize(data.length);
        e.setCompressedSize(data.length);
        e.setCrc(crc.getValue());
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static void copy(File f, OutputStream os) throws IOException {
        java.io.InputStream is = new FileInputStream(f);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        } finally {
            is.close();
        }
    }

    private static boolean isPng(File f) {
        java.io.InputStream is = null;
        try {
            is = new FileInputStream(f);
            byte[] b = new byte[4];
            if (is.read(b) != 4) return false;
            return (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
        } catch (Exception e) {
            return false;
        } finally {
            if (is != null) try {
                is.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 按文件头判断图片格式，扩展名不可信（站点有 .jpg 实际是 png 的情况） */
    private static String imageExt(File f) {
        java.io.InputStream is = null;
        try {
            is = new FileInputStream(f);
            byte[] b = new byte[12];
            int n = is.read(b);
            if (n < 4) return "";
            if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) return "jpg";
            if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
            if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "gif";
            if (n >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                    && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
            return "";
        } catch (Exception e) {
            return "";
        } finally {
            if (is != null) try {
                is.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String mimeOf(String ext) {
        if ("png".equals(ext)) return "image/png";
        if ("gif".equals(ext)) return "image/gif";
        if ("webp".equals(ext)) return "image/webp";
        return "image/jpeg";
    }

    private static String pad(int n) {
        String s = String.valueOf(n);
        while (s.length() < 4) s = "0" + s;
        return s;
    }

    private static String safeId(String s) {
        return s.replaceAll("[^A-Za-z0-9_-]", "");
    }

    private static String nowStamp() {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'",
                java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date());
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&apos;");
                    break;
                default:
                    if (c < 0x20 && c != '\t' && c != '\n') continue;
                    sb.append(c);
            }
        }
        return sb.toString();
    }
}
