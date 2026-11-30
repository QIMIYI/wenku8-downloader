package com.wenku8.reader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.ListView;
import android.widget.TextView;

import com.wenku8.reader.model.Book;
import com.wenku8.reader.model.Chapter;
import com.wenku8.reader.model.DownloadRecord;
import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.ui.RecordAdapter;
import com.wenku8.reader.ui.SearchAdapter;
import com.wenku8.reader.util.Html;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 本轮新增功能的自测：封面地址推导、失败章节记录/重试数据、记录卡片展示。
 * 全部离线，不依赖站点是否可达。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class FeatureTest {

    // ---------------------------------------------------------------- 封面

    @Test
    public void coverUrlFollowsSiteRule() {
        // 已用真实图片逐个验证：/image/{id/1000}/{id}/{id}s.jpg
        assertEquals("https://img.wenku8.com/image/0/999/999s.jpg", Wenku8Client.coverFromId("999"));
        assertEquals("https://img.wenku8.com/image/1/1071/1071s.jpg", Wenku8Client.coverFromId("1071"));
        assertEquals("https://img.wenku8.com/image/2/2345/2345s.jpg", Wenku8Client.coverFromId("2345"));
        assertEquals("https://img.wenku8.com/image/43/43001/43001s.jpg", Wenku8Client.coverFromId("43001"));
        assertEquals("", Wenku8Client.coverFromId("abc"));
        assertEquals("", Wenku8Client.coverFromId(""));
        assertEquals("", Wenku8Client.coverFromId(null));
    }

    @Test
    public void searchHtmlGetsCoverAndAuthor() {
        // 现行搜索页：table.grid 卡片流，同一本书 3 个链接，只有标题带 tiptitle
        String html = "<html><body><table class='grid'><tr><td>"
                + "<div class='card'>"
                + "<a href='/book/1071.htm'><img src='http://img.wenku8.com/image/1/1071/1071s.jpg'></a>"
                + "<a href='/book/1071.htm' tiptitle='狼与香辛料'>狼与香辛料</a>"
                + "<span>作者：支仓冻砂</span><span>已完结</span>"
                + "<a href='/book/1071.htm'>我要阅读</a>"
                + "</div></td></tr>"
                + "<tr><td><div class='card'>"
                + "<a href='/book/2345.htm'><img src='//img.wenku8.com/image/2/2345/2345s.jpg'></a>"
                + "<a href='/book/2345.htm' tiptitle='测试之书'>测试之书</a>"
                + "<span>作者：某作者</span><span>连载</span>"
                + "</div></td></tr></table></body></html>";

        List<Book> books = Wenku8Client.parseSearchHtml(html, "https://www.wenku8.net/");
        assertEquals(2, books.size());

        Book a = books.get(0);
        assertEquals("狼与香辛料", a.title);
        assertEquals("支仓冻砂", a.author);
        assertEquals("完结", a.status);
        // 明文图片地址会被升级成 https，避免被运营商劫持
        assertEquals("https://img.wenku8.com/image/1/1071/1071s.jpg", a.cover);

        Book b = books.get(1);
        assertEquals("测试之书", b.title);
        // 协议相对地址要补成 https
        assertEquals("https://img.wenku8.com/image/2/2345/2345s.jpg", b.cover);
        assertEquals("连载", b.status);
    }

    @Test
    public void searchHtmlWithoutImageFallsBackToIdRule() {
        String html = "<table class='grid'><tr><td><div>"
                + "<a href='/book/999.htm' tiptitle='无封面书'>无封面书</a>"
                + "<span>作者：某人</span>"
                + "</div></td></tr></table>";
        List<Book> books = Wenku8Client.parseSearchHtml(html, "https://www.wenku8.net/");
        assertEquals(1, books.size());
        assertEquals("https://img.wenku8.com/image/0/999/999s.jpg", books.get(0).cover);
    }

    // ---------------------------------------------------------------- 记录

    @Test
    public void recordSurvivesJsonRoundTripWithFailedChapters() {
        DownloadRecord r = new DownloadRecord();
        r.id = "dl_1";
        r.title = "某书";
        r.total = 10;
        r.done = 7;
        r.status = DownloadRecord.DONE;
        r.message = "完成 7 章，失败 3 章";
        r.failed = new ArrayList<>(Arrays.asList(
                chapter("第五章 试炼", "https://a/5.htm", 4, "timeout"),
                chapter("第六章 出发", "https://a/6.htm", 5, "连接被重置")));
        r.chapters = new ArrayList<>(Arrays.asList(
                chapter("第五章 试炼", "https://a/5.htm", 4, ""),
                chapter("第六章 出发", "https://a/6.htm", 5, ""),
                chapter("第七章 归途", "https://a/7.htm", 6, "")));

        DownloadRecord back = DownloadRecord.fromJson(r.toJson());
        assertEquals("dl_1", back.id);
        assertEquals(10, back.total);
        assertEquals(2, back.failedCount());
        assertEquals("第六章 出发", back.failed.get(1).title);
        assertEquals("连接被重置", back.failed.get(1).note);
        assertEquals(5, back.failed.get(1).index);
        assertEquals(3, back.chapters.size());
        assertTrue(back.canRetry());
        assertEquals(2, back.retryChapters().size());
    }

    @Test
    public void successfulRecordDropsChapterListToKeepPrefsSmall() {
        DownloadRecord r = new DownloadRecord();
        r.id = "dl_ok";
        r.total = 2;
        r.done = 2;
        r.status = DownloadRecord.DONE;
        r.chapters = new ArrayList<>(Arrays.asList(
                chapter("一", "https://a/1.htm", 0, ""),
                chapter("二", "https://a/2.htm", 1, "")));
        JSONObject json = r.toJson();
        assertFalse(json.has("chapters"));
        assertFalse(json.has("failed"));
        assertFalse(r.canRetry());
    }

    @Test
    public void failedTaskCanRetryWholeList() {
        DownloadRecord r = new DownloadRecord();
        r.status = DownloadRecord.FAILED;
        r.total = 2;
        r.done = 0;
        r.chapters = new ArrayList<>(Arrays.asList(
                chapter("一", "https://a/1.htm", 0, "断网"),
                chapter("二", "https://a/2.htm", 1, "断网")));
        assertTrue(r.canRetry());
        assertEquals(2, r.retryChapters().size());
    }

    @Test
    public void runningRecordCannotRetry() {
        DownloadRecord r = new DownloadRecord();
        r.status = DownloadRecord.RUNNING;
        r.failed = new ArrayList<>(Arrays.asList(chapter("一", "u", 0, "x")));
        assertFalse(r.canRetry());
    }

    // ---------------------------------------------------------------- 界面

    @Test
    public void recordCardShowsFailedChapterAndRetryButton() {
        Context ctx = RuntimeEnvironment.getApplication();
        RecordAdapter adapter = new RecordAdapter(ctx);
        final DownloadRecord r = new DownloadRecord();
        r.id = "dl_2";
        r.title = "测试书籍";
        r.total = 12;
        r.done = 9;
        r.status = DownloadRecord.DONE;
        r.message = "完成 9 章，失败 3 章";
        r.fileName = "测试书籍.txt";
        r.dirName = "Download";
        r.failed = new ArrayList<>(Arrays.asList(
                chapter("第十一章 雨天", "u11", 10, "timeout"),
                chapter("第十二章 晴天", "u12", 11, "403")));
        r.chapters = new ArrayList<>(r.failed);

        final boolean[] clicked = {false};
        adapter.setOnRetry(new RecordAdapter.OnRetry() {
            @Override
            public void onRetry(DownloadRecord rec) {
                clicked[0] = true;
            }
        });
        adapter.setData(new ArrayList<>(Arrays.asList(r)));

        ListView lv = new ListView(ctx);
        View row = adapter.getView(0, null, lv);

        TextView failed = row.findViewById(R.id.tv_failed);
        assertEquals(View.VISIBLE, failed.getVisibility());
        String text = failed.getText().toString();
        assertTrue(text.contains("失败 2 章"));
        assertTrue(text.contains("第十一章 雨天"));

        View retry = row.findViewById(R.id.btn_retry);
        assertEquals(View.VISIBLE, retry.getVisibility());
        retry.performClick();
        assertTrue("点重试要能回调到 Activity", clicked[0]);
    }

    @Test
    public void recordCardHidesRetryWhenNothingFailed() {
        Context ctx = RuntimeEnvironment.getApplication();
        RecordAdapter adapter = new RecordAdapter(ctx);
        DownloadRecord r = new DownloadRecord();
        r.id = "dl_3";
        r.title = "完好的书";
        r.total = 3;
        r.done = 3;
        r.status = DownloadRecord.DONE;
        adapter.setData(new ArrayList<>(Arrays.asList(r)));

        View row = adapter.getView(0, null, new ListView(ctx));
        assertEquals(View.GONE, row.findViewById(R.id.tv_failed).getVisibility());
        assertEquals(View.GONE, row.findViewById(R.id.btn_retry).getVisibility());
    }

    @Test
    public void searchCardKeepsPlaceholderWithoutCover() {
        Context ctx = RuntimeEnvironment.getApplication();
        SearchAdapter adapter = new SearchAdapter(ctx);
        Book b = new Book();
        b.title = "没有封面的书";
        b.author = "作者";
        b.cover = "";
        adapter.setData(new ArrayList<>(Arrays.asList(b)));

        View row = adapter.getView(0, null, new ListView(ctx));
        assertEquals(View.GONE, row.findViewById(R.id.img_cover).getVisibility());
        assertEquals("没", ((TextView) row.findViewById(R.id.tv_initial)).getText().toString());
    }

    @Test
    public void illustrationPlaceholdersMatchImageOrder() {
        String html = "<html><body><div id=\"content\">"
                + "<p>开头。</p>"
                + "<img src=\"/image/1/1071/a.jpg\">"
                + "<div class=\"divimage\"><a href=\"x\"><img src=\"//img.wenku8.com/image/1/1071/b.jpg\"></a></div>"
                + "<p>（插图013）</p>"
                + "<div class=\"divimage\"><img src=\"c.png\"><img src=\"d.jpg\"></div>"
                + "<p>结束。</p></div></body></html>";
        String base = "https://www.wenku8.net/novel/1/1071/12345.htm";

        String text = Wenku8Client.extractContent(html);
        List<String> imgs = Wenku8Client.extractImages(html, base);

        assertEquals("三处插图共 4 张，占位数量必须和地址数一致", imgs.size(), count(text, "[插图]"));
        assertEquals(4, imgs.size());
        assertEquals("https://www.wenku8.net/image/1/1071/a.jpg", imgs.get(0));
        assertEquals("https://img.wenku8.com/image/1/1071/b.jpg", imgs.get(1));
        assertEquals("https://www.wenku8.net/novel/1/1071/c.png", imgs.get(2));
        assertEquals("https://www.wenku8.net/novel/1/1071/d.jpg", imgs.get(3));
        assertTrue("图注文字要保留，不能当成占位吃掉", text.contains("（插图013）"));
    }

    private static int count(String s, String sub) {
        int n = 0, i = 0;
        while ((i = s.indexOf(sub, i)) >= 0) {
            n++;
            i += sub.length();
        }
        return n;
    }

    @Test
    public void txtDropsIllustrationPlaceholders() {
        String text = "第一段。\n[插图]\n第二段。\n[插图]\n[插图]\n第三段。";
        String txt = Html.stripIllustrationMarks(text);

        assertFalse("TXT 里不能出现 [插图]", txt.contains("[插图]"));
        assertTrue(txt.contains("第一段"));
        assertTrue(txt.contains("第三段"));
        assertFalse("删掉占位后不能留连续空行", txt.contains("\n\n\n"));
    }

    private Chapter chapter(String title, String url, int index, String note) {
        Chapter c = new Chapter(title, url, index);
        c.note = note;
        return c;
    }
}
