package com.wenku8.reader.net;

import com.wenku8.reader.App;
import com.wenku8.reader.model.Book;
import com.wenku8.reader.model.Chapter;
import com.wenku8.reader.model.Volume;
import com.wenku8.reader.util.Browser;
import com.wenku8.reader.util.Html;
import com.wenku8.reader.util.Http;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * wenku8（轻小说文库）抓取与解析。
 *
 * <p>站点结构（2024 后版本）：
 * <ul>
 *   <li>书籍详情：/book/{aid}.htm</li>
 *   <li>目录：/novel/{a}/{b}/index.htm（卷 td.vcss，章节 td.ccss，章节链接是相对路径）</li>
 *   <li>正文：/novel/{a}/{b}/{cid}.htm，正文在 div#content</li>
 *   <li>搜索：/modules/article/search.php（需要登录）</li>
 * </ul>
 * 同时兼容旧版 /book/{aid}/{cid}.htm 结构。
 */
public class Wenku8Client {

    public static final String[] CANDIDATES = {
            "https://www.wenku8.cc",
            "https://www.wenku8.com",
            "https://www.wenku8.net"
    };

    private static final Pattern ROW =
            Pattern.compile("<tr[^>]*>(.*?)</tr>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern BOOK_LINK =
            Pattern.compile("<a[^>]+href=[\"']([^\"']*?/book/(\\d+)\\.htm)[\"'][^>]*>(.*?)</a>",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern AUTHOR_LINK =
            Pattern.compile("<a[^>]+authorarticle\\.php[^>]*>(.*?)</a>",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TD =
            Pattern.compile("<td[^>]*>(.*?)</td>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_LINK =
            Pattern.compile("<a[^>]+href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern CELL =
            Pattern.compile("(<td[^>]*class=[\"'][^\"']*vcss[^\"']*[\"'][^>]*>(.*?)</td>)"
                            + "|(<td[^>]*class=[\"'][^\"']*ccss[^\"']*[\"'][^>]*>(.*?)</td>)",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern LEGACY_CELL =
            Pattern.compile("(<td[^>]*class=[\"'][^\"']*vc_bg[^\"']*[\"'][^>]*>(.*?)</td>)"
                            + "|(<a[^>]+href=[\"']([^\"']*?/book/\\d+/\\d+\\.htm)[\"'][^>]*>(.*?)</a>)",
                    Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    public static class LoginRequiredException extends IOException {
        public LoginRequiredException(String msg) {
            super(msg);
        }
    }

    // ------------------------------------------------------------------ 站点

    public static String base() {
        String s = null;
        try {
            if (App.prefs != null) s = App.prefs.getSite();
        } catch (Throwable ignored) {
        }
        if (s == null || s.trim().length() == 0) s = CANDIDATES[0];
        s = s.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** 保存当前线路；prefs 尚未初始化时静默跳过（用于离线解析测试） */
    private static void saveSite(String site) {
        try {
            if (App.prefs != null) App.prefs.setSite(site);
        } catch (Throwable ignored) {
        }
    }

    public static String hostLabel() {
        String b = base();
        String h = b.replace("https://", "").replace("http://", "");
        int i = h.indexOf('/');
        return i > 0 ? h.substring(0, i) : h;
    }

    public static String normalize(String site) {
        String s = site.trim();
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** 把页面里指向其它 wenku8 域名的链接换回当前线路，避免跨域跳转失败 */
    public static String fixUrl(String u) {
        if (u == null) return null;
        try {
            URI uri = URI.create(u);
            String host = uri.getHost();
            if (host == null || !host.contains("wenku8")) return u;
            if (host.startsWith("img")) return u;
            String b = base();
            URI bu = URI.create(b);
            String path = uri.getRawPath();
            String query = uri.getRawQuery();
            return bu.getScheme() + "://" + bu.getHost()
                    + (path == null ? "" : path)
                    + (query == null ? "" : "?" + query);
        } catch (Exception e) {
            return u;
        }
    }

    /**
     * 按书籍 ID 推导封面地址。
     *
     * <p>搜索结果卡片里只有 /book/{id}.htm，没有图片路径；
     * 而站点封面是固定规则 img.wenku8.com/image/{id/1000}/{id}/{id}s.jpg，
     * 已用真实图片（id=999 / 1071 / 2345）逐条验证。
     * 这样列表不必等页面里的懒加载图片，首屏就能出封面。
     */
    public static String coverFromId(String id) {
        if (id == null) return "";
        String s = id.trim();
        if (!s.matches("\\d{1,9}")) return "";
        long n = Long.parseLong(s);
        return "https://img.wenku8.com/image/" + (n / 1000) + "/" + n + "/" + n + "s.jpg";
    }

    /** 从一段 HTML 里取第一张封面图（兼容 src / data-src / data-original） */
    public static String coverIn(String html, String pageUrl) {
        if (html == null || html.length() == 0) return "";
        Matcher m = Pattern.compile(
                "(?:src|data-src|data-original)\\s*=\\s*[\"']([^\"']*/image/[^\"']+)[\"']",
                Pattern.CASE_INSENSITIVE).matcher(html);
        if (m.find()) {
            String u = Html.abs(pageUrl == null ? base() + "/" : pageUrl, m.group(1));
            if (u.contains("/image/")) {
                // 图片域名支持 https，优先用加密连接，避免明文被劫持
                if (u.startsWith("http://img.wenku8.com")) {
                    u = "https://" + u.substring(7);
                }
                return u;
            }
        }
        return "";
    }

    /** 依次探测候选域名，优先没有“关闭”公告的线路 */
    public static String detectSite() throws IOException {
        LinkedHashSet<String> list = new LinkedHashSet<>();
        String saved = App.prefs.getSite();
        if (saved != null && saved.trim().length() > 0) list.add(normalize(saved));
        for (String c : CANDIDATES) list.add(c);

        String last = null;
        String fallback = null;
        for (String b : list) {
            try {
                Http.Resp r = Http.get(b + "/index.php", b + "/", 8000, 12000);
                if (r.code == 200 && r.text != null && r.text.length() > 800) {
                    if (!r.text.contains("本站正式关闭")) {
                        saveSite(b);
                        return b;
                    }
                    if (fallback == null) fallback = b;
                }
                last = "HTTP " + r.code;
            } catch (Exception e) {
                last = e.getClass().getSimpleName();
            }
        }
        if (fallback != null) {
            saveSite(fallback);
            return fallback;
        }
        throw new IOException("所有线路均不可达（" + last + "）。请检查网络，或在设置中更换镜像域名。");
    }

    // ------------------------------------------------------------------ 搜索

    /**
     * 搜索。站点搜索接口强制要求登录，未登录会 302 到 login.php。
     *
     * <p>策略：当前线路失败（登录拦截 / 网络错误）时依次换其它镜像域名，
     * 因为登录 Cookie 可能只属于其中某一个域。
     */
    public static final int MODE_TITLE = 0;
    public static final int MODE_AUTHOR = 1;
    public static final int MODE_AID = 2;

    public static List<Book> search(String keyword) throws IOException {
        return search(keyword, MODE_TITLE);
    }

    /**
     * @param mode {@link #MODE_TITLE} 按书名，{@link #MODE_AUTHOR} 按作者，{@link #MODE_AID} 编号直达
     */
    public static List<Book> search(String keyword, int mode) throws IOException {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.length() == 0) return new ArrayList<>();

        // 编号直达：不经过搜索接口，直接拼书籍页
        if (mode == MODE_AID) {
            Book b = bookFromInput(kw);
            if (b == null) {
                String digits = kw.replaceAll("[^0-9]", "");
                if (digits.length() > 0) b = bookFromInput(digits);
            }
            if (b == null) {
                throw new IOException("编号直达需要输入数字编号（如 1），或粘贴书籍链接");
            }
            List<Book> one = new ArrayList<>();
            one.add(b);
            return one;
        }

        // 书名模式：粘贴完整链接时直接打开（纯数字仍当书名搜）
        if (mode == MODE_TITLE) {
            String lower = kw.toLowerCase();
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                Book direct = bookFromInput(kw);
                if (direct != null) {
                    List<Book> one = new ArrayList<>();
                    one.add(direct);
                    return one;
                }
            }
        }

        final String type = mode == MODE_AUTHOR ? "author" : "articlename";

        LinkedHashSet<String> domains = new LinkedHashSet<>();
        domains.add(base());
        for (String c : CANDIDATES) domains.add(normalize(c));

        boolean blocked = false;
        String lastErr = null;

        for (String d : domains) {
            try {
                List<Book> a = searchOn(d, kw, type, "GBK");
                if (a.isEmpty() && mode == MODE_TITLE) a = searchOn(d, kw, type, "UTF-8");
                if (a.isEmpty() && mode == MODE_TITLE) a = searchOn(d, kw, "author", "GBK");
                if (!a.isEmpty()) {
                    saveSite(d);
                    return a;
                }
                // 页面正常但确实没有结果
                saveSite(d);
                return new ArrayList<>();
            } catch (LoginRequiredException e) {
                blocked = true;
                lastErr = e.getMessage();
            } catch (IOException e) {
                lastErr = e.getMessage();
            }
        }

        if (blocked) {
            throw new LoginRequiredException(hasCookie()
                    ? "登录状态已失效，搜索结果为空。请重新登录后再试"
                    : "搜索需要登录，请先在应用内登录 wenku8 账号");
        }
        throw new IOException(lastErr == null ? "搜索失败" : lastErr);
    }

    private static List<Book> searchOn(String domain, String keyword, String type, String charset)
            throws IOException {
        String q = URLEncoder.encode(keyword, charset);
        String url = domain + "/modules/article/search.php?searchtype=" + type + "&searchkey=" + q;
        Http.Resp r = Http.get(url, domain + "/");
        String finalUrl = r.finalUrl == null ? "" : r.finalUrl;

        if (finalUrl.contains("login.php")) {
            throw new LoginRequiredException("需要登录");
        }
        if (r.code >= 500) throw new IOException("站点错误（HTTP " + r.code + "）");
        if (r.code == 403) throw new IOException("站点拒绝访问（403）");
        if (r.code >= 400) throw new IOException("搜索失败（HTTP " + r.code + "）");

        String html = r.text == null ? "" : r.text;
        if (looksLikeLoginPage(html)) {
            throw new LoginRequiredException("需要登录");
        }

        List<Book> list = parseSearchHtml(html, domain);

        // 只搜到一本时站点会直接跳到书籍页 / 目录页
        if (list.isEmpty()) {
            if (finalUrl.contains("/book/")) {
                Book one = parseBookPage(html, finalUrl);
                if (one.title.length() > 0) list.add(one);
            } else if (finalUrl.matches(".*/novel/\\d+/\\d+.*")) {
                Book one = new Book();
                one.url = finalUrl;
                one.title = Html.stripLine(Html.pick(html, "<title>(.*?)</title>", 1));
                int bar = one.title.indexOf('_');
                if (bar > 0) one.title = one.title.substring(0, bar);
                one.title = one.title.replace("全文阅读", "").replace("轻小说文库", "").trim();
                one.status = "轻小说";
                if (one.title.length() > 0) list.add(one);
            }
        }

        // 关键：搜索页往往带“推荐阅读 / 最新入库”等版面，
        // 必须只保留真正和关键词相关的条目，否则会搜出满屏无关的书。
        return keepRelevant(list, keyword, "author".equals(type));
    }

    /**
     * 按关键词过滤结果，避免把页面上的推荐位当成搜索结果。
     * 命中规则：标题包含关键词，或关键词中 60% 的字出现在标题里。
     */
    public static List<Book> keepRelevant(List<Book> list, String keyword, boolean byAuthor) {
        if (list == null || list.isEmpty()) return list;
        List<Book> out = new ArrayList<>();
        for (Book b : list) {
            if (matches(b.title, keyword) || (byAuthor && matches(b.author, keyword))) {
                out.add(b);
            }
        }
        // 结果本来就很少时，可能只是译名/简繁差异，不做过滤
        if (out.isEmpty() && list.size() <= 3) return list;
        return out;
    }

    private static boolean matches(String text, String keyword) {
        if (text == null || text.length() == 0) return false;
        if (keyword == null || keyword.trim().length() == 0) return true;
        String t = text.toLowerCase();
        String k = keyword.toLowerCase().replace(" ", "").replace("\u3000", "");
        if (k.length() == 0) return true;
        if (t.contains(k)) return true;
        if (k.length() == 1) return false;
        int hit = 0, total = 0;
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (Character.isWhitespace(c)) continue;
            total++;
            if (t.indexOf(c) >= 0) hit++;
        }
        return total > 0 && hit >= Math.max(1, (int) Math.ceil(total * 0.6));
    }

    /** 登录页特征：有登录表单但没有书籍链接 */
    private static boolean looksLikeLoginPage(String html) {
        if (html == null || html.length() == 0) return true;
        if (html.contains("/book/") || html.contains("/novel/")) return false;
        return html.contains("loginform")
                || (html.contains("用户名") && html.contains("密码") && html.contains("登录"));
    }

    /** 用户直接输入书籍 ID 或链接 */
    public static Book bookFromInput(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() == 0) return null;
        String url = null;
        if (s.matches("\\d{1,8}")) {
            url = base() + "/book/" + s + ".htm";
        } else if (s.matches("(?i)https?://[^\\s]*(?:/book/\\d+\\.htm|/novel/\\d+/\\d+/?(?:index\\.htm)?)(?:[?#].*)?")) {
            url = fixUrl(s);
        } else {
            return null;
        }
        Book b = new Book();
        b.url = url;
        b.title = s.matches("\\d{1,8}") ? ("书籍 " + s) : s;
        b.author = "";
        b.status = "直接打开";
        return b;
    }

    /**
     * 解析搜索结果页。不依赖固定表格结构：全文扫描指向书籍的链接，
     * 兼容 /book/1.htm 与 /novel/0/1/index.htm 两种形态。
     */
    public static List<Book> parseSearchHtml(String html, String baseUrl) {
        if (html == null || html.length() == 0) return new ArrayList<>();
        String region = searchRegion(html);
        List<Book> list = parseAnchors(region == null ? html : region, baseUrl);
        if (list.isEmpty() && region != null) list = parseAnchors(html, baseUrl);
        return list;
    }

    /** 搜索结果区：表格 class=grid，或 div#content */
    private static String searchRegion(String html) {
        Matcher m = SEARCH_TABLE.matcher(html);
        if (m.find()) return m.group(1);
        m = SEARCH_CONTENT_DIV.matcher(html);
        if (m.find()) return m.group(1);
        return null;
    }

    /** 按表格行解析：每行第一列是书名链接，第二列是作者 */
    private static List<Book> parseTableRows(String html, String baseUrl) {
        List<Book> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Matcher rows = ROW.matcher(html);
        while (rows.find()) {
            String row = rows.group(1);
            List<String> tds = new ArrayList<>();
            Matcher tm = TD.matcher(row);
            while (tm.find()) tds.add(tm.group(1));
            if (tds.isEmpty()) continue;

            int bookTd = -1;
            String bookHref = null;
            String title = "";
            // 同一格里有封面链接和标题链接，封面那个没有文字，
            // 必须继续往后找真正带书名的链接，不能拿到第一个就收手
            for (int i = 0; i < tds.size() && bookHref == null; i++) {
                Matcher cand = BOOK_ANCHOR.matcher(tds.get(i));
                while (cand.find()) {
                    if (!isBookHref(cand.group(1))) continue;
                    String t = Html.stripLine(cand.group(2));
                    if (!isBookTitle(t)) {
                        t = Html.stripLine(Html.pick(cand.group(2),
                                "<img[^>]+alt=[\"']([^\"']{1,60})[\"']", 1));
                    }
                    if (!isBookTitle(t)) continue;
                    bookTd = i;
                    bookHref = cand.group(1);
                    title = t.trim();
                    break;
                }
            }
            if (bookTd < 0 || bookHref == null) continue;

            String full = fixUrl(Html.abs(baseUrl, bookHref));
            if (!seen.add(full)) continue;

            Book book = new Book();
            book.url = full;
            book.title = title;
            book.status = "轻小说";
            Matcher idm = BOOK_ID.matcher(full);
            String rowId = idm.find() ? (idm.group(1) != null ? idm.group(1) : "") : "";
            book.cover = coverIn(row, baseUrl);
            if (book.cover.length() == 0) book.cover = coverFromId(rowId);

            // 作者：优先取书名列的下一列
            String author = "";
            if (bookTd + 1 < tds.size()) author = cleanAuthorCell(tds.get(bookTd + 1));
            if (author.length() == 0) {
                Matcher am = AUTHOR_RE.matcher(row);
                if (am.find()) author = clipAuthor(Html.stripLine(am.group(1)));
            }
            book.author = author;

            String rowText = Html.stripLine(row);
            if (rowText.contains("已完结") || rowText.contains("完结")) book.status = "完结";
            else if (rowText.contains("连载")) book.status = "连载";

            list.add(book);
        }
        return list;
    }

    private static String cleanAuthorCell(String cell) {
        if (cell == null) return "";
        String t = Html.stripLine(cell).trim();
        if (t.length() == 0 || t.length() > 24) return "";
        if (t.matches(".*\\d{2,}.*")) return "";                    // 字数、日期
        if (t.contains("完结") || t.contains("连载") || t.contains("字")) return "";
        if (t.contains("作者") || t.contains("：") || t.contains(":")) {
            Matcher m = AUTHOR_RE.matcher(cell);
            if (m.find()) return clipAuthor(Html.stripLine(m.group(1)));
            return "";
        }
        return t;
    }

    private static List<Book> parseAnchors(String html, String baseUrl) {
        // 结果表格优先：第 1 列书名，第 2 列作者（作者单元格里通常没有“作者：”前缀）
        List<Book> byRows = parseTableRows(html, baseUrl);
        if (!byRows.isEmpty()) return byRows;

        // 现行搜索页是“卡片流”：一张卡片里同一本书有 3 个 /book/{id}.htm 链接
        // （封面、标题、“我要阅读”），只有标题那个带 tiptitle。
        // 必须按书籍 ID 聚合、优先取 tiptitle，否则会被无标题的封面链接占位。
        Map<String, Book> map = new LinkedHashMap<>();
        Matcher m = A_TAG.matcher(html);
        while (m.find()) {
            String attrs = m.group(1);
            String href = attr(attrs, HREF_ATTR);
            if (href == null) continue;
            Matcher bm = BOOK_ID.matcher(href);
            if (!bm.find()) continue;
            String id = bm.group(1) != null ? bm.group(1) : (bm.group(2) + "/" + bm.group(3));

            String title = attr(attrs, TIP_ATTR);
            if (!isBookTitle(title)) title = Html.stripLine(m.group(2));
            if (!isBookTitle(title)) {
                title = Html.stripLine(Html.pick(m.group(2),
                        "<img[^>]+alt=[\"']([^\"']{1,60})[\"']", 1));
            }
            if (!isBookTitle(title)) continue;
            title = title.trim();

            Book book = map.get(id);
            if (book == null) {
                book = new Book();
                book.url = fixUrl(Html.abs(baseUrl, href));
                book.title = title;
                book.status = "轻小说";
                book.cover = coverFromId(id);
                map.put(id, book);
            } else if (title.length() > book.title.length()) {
                book.title = title;
            }

            // 作者/完结状态紧跟在标题之后，窗口截断到下一本书之前
            int from = m.start();
            int to = Math.min(html.length(), m.end() + 700);
            String tail = html.substring(from, to);
            int next = indexOfIgnoreCase(tail, "/book/", m.end() - from + 1);
            if (next > 0) tail = tail.substring(0, next);
            if (book.author == null || book.author.length() == 0) {
                Matcher am = AUTHOR_RE.matcher(tail);
                if (am.find()) book.author = clipAuthor(Html.stripLine(am.group(1)));
            }
            String ctx = Html.stripLine(tail);
            if (ctx.contains("已完结") || ctx.contains("完结")) book.status = "完结";
            else if (ctx.contains("连载")) book.status = "连载";

            if (book.cover == null || book.cover.length() == 0) {
                String c = coverIn(tail, baseUrl);
                if (c.length() == 0) c = coverFromId(id);
                book.cover = c;
            }
        }
        return new ArrayList<>(map.values());
    }

    private static String attr(String attrs, Pattern p) {
        if (attrs == null) return null;
        Matcher m = p.matcher(attrs);
        return m.find() ? m.group(1) : null;
    }

    private static String clipAuthor(String a) {
        if (a == null) return "";
        a = a.trim();
        if (a.length() > 24) a = a.substring(0, 24);
        return a;
    }

    private static final Pattern BOOK_ANCHOR = Pattern.compile(
            "<a\\s[^>]*href=[\"']([^\"']*?/(?:book/\\d+\\.htm|novel/\\d+/\\d+(?:/index\\.htm)?/?))[\"'][^>]*>(.*?)</a>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    /** 当前搜索页的卡片结构：一个 <a> 上可能只带 tiptitle，正文为空 */
    private static final Pattern A_TAG = Pattern.compile(
            "<a\\b([^>]*)>(.*?)</a>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern HREF_ATTR = Pattern.compile(
            "href\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern TIP_ATTR = Pattern.compile(
            "tiptitle\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOOK_ID = Pattern.compile(
            "/(?:book/(\\d+)\\.htm|novel/(\\d+)/(\\d+)/?(?:index\\.htm)?)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SEARCH_TABLE = Pattern.compile(
            "<table[^>]+class=[\"'][^\"']*\\bgrid\\b[^\"']*[\"'][^>]*>(.*?)</table>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern SEARCH_CONTENT_DIV = Pattern.compile(
            "<div[^>]+id=[\"'](?:content|searchresult|sitembox)[\"'][^>]*>(.*?)</div>",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern AUTHOR_RE = Pattern.compile(
            "作[ \\t\\u00a0]*者[ \\t\\u00a0]*[：:][ \\t\\u00a0]*(?:<[^>]*>[ \\t\\u00a0]*)*([^<\\s|，,/\\\\]{1,24})");

    /** 只接受指向"书"的链接，排除 /novel/0/1/128447.htm 这类章节链接 */
    private static boolean isBookHref(String href) {
        if (href == null) return false;
        String h = href;
        int q = h.indexOf('?');
        if (q > 0) h = h.substring(0, q);
        int hash = h.indexOf('#');
        if (hash > 0) h = h.substring(0, hash);
        return h.matches(".*/(?:book/\\d+\\.htm|novel/\\d+/\\d+/?|novel/\\d+/\\d+/index\\.htm)$");
    }

    private static boolean isBookTitle(String t) {
        if (t == null) return false;
        t = t.trim();
        if (t.length() < 1 || t.length() > 60) return false;
        if (t.matches("[0-9０-９\\s.、,，]+")) return false;
        String[] bad = {"更多", "目录", "首页", "上一页", "下一页", "末页", "最新章节",
                "点击阅读", "查看", "加入书架", "立即阅读", "全本", "返回目录"};
        for (String b : bad) {
            if (t.equals(b)) return false;
        }
        return true;
    }

    /** WebView 兜底：把已经渲染好的 HTML 当成页面来解析 */
    public static Book parseLoadedPage(String html, String pageUrl) {
        Book book = new Book();
        book.url = pageUrl;
        if (pageUrl.matches(".*/novel/\\d+/\\d+/(?:index\\.htm)?.*")) {
            parseNovelIndex(book, html, pageUrl);
            if (book.chapterCount() == 0) parseLegacyChapters(book, html, pageUrl);
            if (book.chapterCount() > 0) {
                fillIndexTitle(book, html);
                fillIndexCover(book, html, pageUrl);
            }
            return book;
        }
        book = parseBookPage(html, pageUrl);
        return book;
    }

    /** 从书籍页 HTML 里找目录页地址（找不到返回 null） */
    public static String indexUrlIn(String html, String pageUrl) {
        return findIndexUrl(html, pageUrl);
    }

    // ------------------------------------------------------------------ 抓页面

    /** 刚失败过的线路，10 分钟内不再优先尝试，避免每章都先撞一次 403 */
    private static final java.util.Map<String, Long> BAD_LINES =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long BAD_TTL = 10 * 60 * 1000L;

    private static boolean isBad(String d) {
        Long t = BAD_LINES.get(d);
        return t != null && t > System.currentTimeMillis();
    }

    private static void markBad(String d) {
        BAD_LINES.put(d, System.currentTimeMillis() + BAD_TTL);
    }

    /** 当前线路 + 全部镜像，去重后按顺序尝试 */
    private static List<String> orderedDomains() {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        set.add(base());
        for (String c : CANDIDATES) set.add(normalize(c));
        return new ArrayList<>(set);
    }

    private static String pathAndQuery(String url) {
        try {
            URI u = URI.create(url);
            String p = u.getRawPath();
            if (p == null || p.length() == 0) p = "/";
            String q = u.getRawQuery();
            return q == null ? p : p + "?" + q;
        } catch (Exception e) {
            return url;
        }
    }

    /**
     * 打开一个站内页面：403 / 502 / 超时都会自动换镜像再试。
     * 镜像之间内容一致，成功的那条会成为后续请求的线路。
     */
    public static Http.Resp getPage(String rawUrl) throws IOException {
        String url = fixUrl(rawUrl);

        // 1) 首选浏览器内核：站点对 HttpURLConnection 这类客户端经常直接回 403，
        //    浏览器走的是和手机 Chrome 一样的网络栈，能过站点的人机校验。
        String browserErr = null;
        if (Browser.available()) {
            try {
                String html = Browser.fetch(url, 45);
                Http.Resp r = new Http.Resp();
                r.code = 200;
                String realBase = Browser.currentBase();
                r.finalUrl = realBase != null ? realBase + pathAndQuery(url) : url;
                r.text = html;
                r.contentType = "text/html; charset=gbk";
                try {
                    r.data = html.getBytes("GBK");
                } catch (Exception ignored) {
                }
                if (realBase != null) saveSite(realBase);
                return r;
            } catch (Exception e) {
                browserErr = e.getMessage();
            }
        }

        // 2) 直连 + 多线路兜底
        String path = pathAndQuery(url);
        StringBuilder tried = new StringBuilder();
        List<String> lines = orderedDomains();
        // 健康的线路排前面，刚失败过的放后面
        List<String> sorted = new ArrayList<>();
        for (String d : lines) if (!isBad(d)) sorted.add(d);
        for (String d : lines) if (isBad(d)) sorted.add(d);

        for (String d : sorted) {
            try {
                Http.Resp r = Http.get(d + path, d + "/", 10000, 20000);
                boolean ok = r.code == 200 && r.text != null && r.text.length() > 400
                        && !r.text.contains("Attention Required");
                if (ok) {
                    BAD_LINES.remove(d);
                    saveSite(d);
                    return r;
                }
                markBad(d);
                tried.append(hostOf(d)).append(" HTTP ").append(r.code).append("；");
            } catch (Exception e) {
                markBad(d);
                tried.append(hostOf(d)).append(" ").append(e.getClass().getSimpleName()).append("；");
            }
        }
        StringBuilder msg = new StringBuilder("打不开这个页面");
        if (browserErr != null) msg.append("：浏览器 ").append(browserErr);
        if (tried.length() > 0) {
            msg.append(browserErr != null ? "；直连 " : "：");
            msg.append(tried.toString().trim());
        }
        throw new IOException(msg.toString());
    }

    /** 从完整 URL 取 scheme://host，作为线路 */
    private static String baseOf(String url) {
        try {
            URI u = URI.create(url);
            String scheme = u.getScheme() == null ? "https" : u.getScheme();
            String host = u.getHost();
            return host == null ? base() : scheme + "://" + host;
        } catch (Exception e) {
            return base();
        }
    }

    private static String hostOf(String d) {
        try {
            String h = URI.create(d).getHost();
            return h == null ? d : h;
        } catch (Exception e) {
            return d;
        }
    }

    // ------------------------------------------------------------------ 目录

    public static Book loadBook(String rawUrl) throws IOException {
        String url = fixUrl(rawUrl);
        Http.Resp r;
        try {
            r = getPage(url);
        } catch (IOException e) {
            throw new IOException("打开书籍页失败：" + e.getMessage()
                    + "。可换 Wi-Fi / 流量再试，或用「网页」入口直接看。");
        }

        String pageUrl = r.finalUrl == null ? url : r.finalUrl;
        if (pageUrl.contains("login.php") && !url.contains("login.php")) {
            throw new LoginRequiredException("打开书籍页需要登录，请先登录");
        }

        Book book = new Book();
        book.url = pageUrl;

        // 输入本身就是目录页（搜索结果常常直接给 /novel/x/y/ 或 index.htm）
        if (pageUrl.matches(".*/novel/\\d+/\\d+/(?:index\\.htm)?.*")) {
            parseNovelIndex(book, r.text, pageUrl);
            if (book.chapterCount() == 0) {
                parseLegacyChapters(book, r.text, pageUrl);
            }
            if (book.chapterCount() > 0) {
                fillIndexTitle(book, r.text);
                fillIndexCover(book, r.text, pageUrl);
                return book;
            }
        }

        book = parseBookPage(r.text, pageUrl);

        // 新版：书籍页只有详情，目录在 /novel/x/y/index.htm
        if (book.chapterCount() == 0) {
            String indexUrl = findIndexUrl(r.text, pageUrl);
            if (indexUrl != null) {
                Http.Resp ir = getPage(indexUrl);
                if (ir.code < 400) {
                    parseNovelIndex(book, ir.text, ir.finalUrl == null ? indexUrl : ir.finalUrl);
                    if (book.title.length() == 0) fillIndexTitle(book, ir.text);
                }
            }
        }
        return book;
    }

    /** 目录页没有书名时，从 <title> 与面包屑里补 */
    private static void fillIndexTitle(Book book, String html) {
        if (book.title != null && book.title.length() > 0) return;
        String raw = Html.stripLine(Html.pick(html, "<title>(.*?)</title>", 1));
        String t = cleanSiteTitle(raw);
        if (t.length() == 0) {
            t = cleanSiteTitle(Html.stripLine(Html.pick(html, "<h1[^>]*>(.*?)</h1>", 1)));
        }
        book.title = t;
    }

    /**
     * 目录页的 title 长这样：
     * 「书名小说在线阅读与TXT电子书下载-作者-其他文库-轻小说文库(www.wenku8.com)」
     * 或者「书名小说_轻小说文库」。统一裁成书名为止。
     */
    private static String cleanSiteTitle(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        // 去掉末尾的括号域名
        t = t.replaceAll("\\s*[\\(（][^\\)）]*[\\)）]\\s*$", "").trim();
        // 遇到站点惯用后缀就截断
        String[] marks = {"小说在线阅读", "在线阅读", "全文阅读", "最新章节", "TXT电子书",
                "电子书下载", "小说下载", "免费阅读", "_轻小说文库", "_轻小说", "-轻小说文库"};
        int cut = -1;
        for (String m : marks) {
            int i = t.indexOf(m);
            if (i > 1 && (cut < 0 || i < cut)) cut = i;
        }
        if (cut > 1) t = t.substring(0, cut);
        // 「书名-作者-分类」的连字符
        int bar = t.indexOf('-');
        if (bar > 1) t = t.substring(0, bar);
        int us = t.indexOf('_');
        if (us > 1) t = t.substring(0, us);
        t = t.replaceAll("[_\\-|/,，。]+$", "").trim();
        if (t.endsWith("小说") && t.length() > 4) t = t.substring(0, t.length() - 2).trim();
        return t;
    }

    private static void fillIndexCover(Book book, String html, String pageUrl) {
        String src = Html.pick(html, "<img[^>]+src=[\"']([^\"']+/image/[^\"']+)[\"']", 1);
        if (src == null) src = Html.pick(html, "<img[^>]+src=[\"']([^\"']+files/article/image[^\"']+)[\"']", 1);
        if (src != null) book.cover = fixUrl(Html.abs(pageUrl, src));
    }

    private static String findIndexUrl(String html, String pageUrl) {
        String u = Html.pick(html, "href=[\"']([^\"']*/novel/\\d+/\\d+/index\\.htm)[\"']", 1);
        if (u == null) {
            u = Html.pick(html, "href=[\"']([^\"']*index\\.htm)[\"'][^>]*>\\s*(?:小说目录|目录|章节目录)", 1);
        }
        if (u == null) return null;
        return fixUrl(Html.abs(pageUrl, u));
    }

    public static Book parseBookPage(String html, String pageUrl) {
        Book book = new Book();
        book.url = pageUrl;

        String title = Html.stripLine(Html.pick(html,
                "<div[^>]+id=[\"']title[\"'][^>]*>(.*?)</div>", 1));
        if (title.length() == 0) {
            title = Html.stripLine(Html.pick(html,
                    "<b>([^<]{1,80})</b>\\s*\\[\\s*<a[^>]*uservote", 1));
        }
        if (title.length() == 0) {
            String t = Html.pick(html, "<title>(.*?)</title>", 1);
            if (t != null) {
                t = Html.unescape(t).trim();
                t = t.replaceAll("\\s*[-_|]\\s*(轻小说文库|轻小说).*$", "");
                int idx = t.indexOf(" - ");
                if (idx > 0) t = t.substring(0, idx);
                title = t.trim();
            }
        }
        book.title = title;

        String author = Html.stripLine(Html.pick(html,
                "(?:小说作者|作[ \\t]*者)[：:][ \\t]*([^<\\n]{1,40})", 1));
        if (author.length() == 0) {
            String w = Html.divById(html, "writer");
            author = Html.stripLine(w).replaceAll("^作[ \\t]*者[：:]", "").trim();
        }
        if (author.length() > 40) author = author.substring(0, 40);
        book.author = author;

        String status = Html.stripLine(Html.pick(html,
                "文章状态[：:][ \\t]*([^<\\n]{1,20})", 1));
        if (status.length() == 0) {
            if (html.contains("已完结")) status = "已完结";
            else if (html.contains("连载")) status = "连载中";
        }
        book.status = status;

        String intro = Html.stripLine(Html.pick(html,
                "内容简介[：:][ \\t]*</span>[ \\t]*<br\\s*/?>[ \\t]*<span[^>]*>(.*?)</span>", 1));
        if (intro.length() == 0) intro = Html.stripLine(Html.divById(html, "intro"));
        if (intro.length() == 0) {
            intro = Html.stripLine(Html.pick(html,
                    "<meta[^>]+name=[\"']description[\"'][^>]+content=[\"']([^\"']*)", 1));
        }
        book.intro = intro;

        String cover = Html.pick(html,
                "<img[^>]+src=[\"']([^\"']*(?:img\\.wenku8|/image/)[^\"']*)", 1);
        if (cover == null) {
            cover = Html.pick(html,
                    "<meta[^>]+property=[\"']og:image[\"'][^>]+content=[\"']([^\"']+)", 1);
        }
        book.cover = cover == null ? "" : Html.abs(pageUrl, cover);

        parseNovelIndex(book, html, pageUrl);
        if (book.chapterCount() == 0) {
            parseLegacyChapters(book, html, pageUrl);
        }
        return book;
    }

    /** 新版目录：td.vcss 是卷，td.ccss 里是章节（相对链接） */
    private static void parseNovelIndex(Book book, String html, String pageUrl) {
        Set<String> seen = new HashSet<>();
        for (Volume v : book.volumes) {
            for (Chapter c : v.chapters) seen.add(c.url);
        }
        Matcher m = CELL.matcher(html);
        Volume cur = book.volumes.isEmpty() ? null : book.volumes.get(book.volumes.size() - 1);

        while (m.find()) {
            if (m.group(2) != null) {
                String name = Html.stripLine(m.group(2));
                if (name.length() == 0 || name.length() > 100) continue;
                cur = new Volume(name);
                book.volumes.add(cur);
                continue;
            }
            String cell = m.group(4);
            if (cell == null) continue;
            Matcher am = ANY_LINK.matcher(cell);
            while (am.find()) {
                String href = am.group(1);
                String name = Html.stripLine(am.group(2));
                if (href.startsWith("javascript") || href.startsWith("#")) continue;
                if (!href.endsWith(".htm")) continue;
                if (name.length() == 0) continue;
                String abs = fixUrl(Html.abs(pageUrl, href));
                if (!seen.add(abs)) continue;
                if (cur == null) {
                    cur = new Volume("正文");
                    book.volumes.add(cur);
                }
                if (name.length() > 120) name = name.substring(0, 120);
                cur.chapters.add(new Chapter(name, abs));
            }
        }
    }

    /** 旧版目录：td.vc_bg 卷 + /book/{aid}/{cid}.htm 章节 */
    private static void parseLegacyChapters(Book book, String html, String pageUrl) {
        Set<String> seen = new HashSet<>();
        Matcher m = LEGACY_CELL.matcher(html);
        Volume cur = null;
        while (m.find()) {
            if (m.group(2) != null) {
                String inner = m.group(2);
                if (inner.contains("/book/")) {
                    Matcher am = ANY_LINK.matcher(inner);
                    while (am.find()) {
                        addLegacy(book, am.group(1), am.group(2), pageUrl, seen);
                    }
                    continue;
                }
                String name = Html.stripLine(inner);
                if (name.length() == 0 || name.length() > 100) continue;
                if (name.contains("文章名称") || name.contains("小说名称")) continue;
                cur = new Volume(name);
                book.volumes.add(cur);
            } else if (m.group(4) != null) {
                addLegacy(book, m.group(4), m.group(5), pageUrl, seen);
            }
        }
    }

    private static void addLegacy(Book book, String href, String rawName, String pageUrl,
                                  Set<String> seen) {
        String abs = fixUrl(Html.abs(pageUrl, href));
        if (!seen.add(abs)) return;
        String name = Html.stripLine(rawName);
        if (name.length() == 0) name = "无标题章节";
        if (name.length() > 120) name = name.substring(0, 120);
        Volume cur = book.volumes.isEmpty() ? null : book.volumes.get(book.volumes.size() - 1);
        if (cur == null) {
            cur = new Volume("正文");
            book.volumes.add(cur);
        }
        cur.chapters.add(new Chapter(name, abs));
    }

    // ------------------------------------------------------------------ 正文

    /** 章节页：正文 + 插图地址，图片顺序与正文里的 [插图] 占位严格一一对应 */
    public static class ChapterPage {
        public String text = "";
        public List<String> images = new ArrayList<>();
    }

    public static ChapterPage loadChapterPage(String rawUrl) throws IOException {
        String url = fixUrl(rawUrl);
        Http.Resp r = getPage(url);
        String finalUrl = r.finalUrl == null || r.finalUrl.length() == 0 ? url : r.finalUrl;
        if (finalUrl.contains("login.php")) {
            throw new LoginRequiredException("章节需要登录后阅读，请先登录");
        }

        String text = extractContent(r.text);
        if (text == null || text.trim().length() == 0) {
            throw new LoginRequiredException("正文为空，可能需要登录后才能阅读");
        }
        String compact = text.replaceAll("\\s", "");
        if (compact.length() < 200 && (compact.contains("请登录") || compact.contains("登录后")
                || compact.contains("没有权限") || compact.contains("VIP"))) {
            throw new LoginRequiredException("该章节需要登录后阅读，请先在应用内登录");
        }
        ChapterPage page = new ChapterPage();
        page.text = text;
        page.images = extractImages(r.text, finalUrl);
        return page;
    }

    public static String loadChapter(String rawUrl) throws IOException {
        return loadChapterPage(rawUrl).text;
    }

    public static String extractContent(String html) {
        String body = contentBody(html);
        if (body == null) return null;
        body = stripIllustrations(body);

        String text = Html.strip(body);
        text = Html.cleanBody(text);
        text = text.replaceAll("(?m)^\\s*(上一章|下一章|返回目录|加入书签|章节报错|回目录)\\s*$", "");
        text = text.replaceAll("(?m)^\\s*本文来自\\s*轻小说文库.*$", "");
        text = text.replaceAll("\\n{3,}", "\n\n");
        return text.trim();
    }

    /** 取 div#content 内部 HTML，顺手去掉广告位、脚本、样式 */
    private static String contentBody(String html) {
        if (html == null) return null;
        Matcher m = Pattern.compile("<div[^>]+id=[\"']content[\"'][^>]*>",
                Pattern.CASE_INSENSITIVE).matcher(html);
        if (!m.find()) return null;
        int start = m.end();
        int end = matchingDivEnd(html, start);
        if (end < 0) end = html.length();
        if (end <= start) return null;
        String body = html.substring(start, end);
        body = body.replaceAll("(?is)<ul[^>]*id=[\"']contentdp[\"'][^>]*>.*?</ul>", " ");
        body = body.replaceAll("(?is)<script.*?</script>", " ");
        body = body.replaceAll("(?is)<style.*?</style>", " ");
        return body;
    }

    /** 插图块（div.divimage）或单张图片，按文档顺序匹配 */
    private static final Pattern ILLUS_OR_IMG = Pattern.compile(
            "(?is)<div[^>]*class=[\"'][^\"']*divimage[^\"']*[\"'][^>]*>.*?</div>|<img\\b[^>]*>");

    private static final Pattern IMG_SRC = Pattern.compile(
            "(?i)<img\\b[^>]*?\\b(?:data-src|data-original|src)\\s*=\\s*[\"']([^\"']+)[\"']");

    private static final Pattern IMG_TAG = Pattern.compile("(?i)<img\\b");

    /**
     * 把插图换成 [插图] 占位。一个 divimage 里如果塞了多张图，就出多个占位，
     * 保证占位数量与 extractImages() 返回的地址数量完全一致，打包时能按序对上。
     */
    private static String stripIllustrations(String body) {
        Matcher m = ILLUS_OR_IMG.matcher(body);
        StringBuffer sb = new StringBuffer(body.length());
        while (m.find()) {
            String seg = m.group();
            int n = countImgs(seg);
            StringBuilder rep = new StringBuilder();
            for (int i = 0; i < n; i++) rep.append("\n[插图]\n");
            m.appendReplacement(sb, Matcher.quoteReplacement(n == 0 ? " " : rep.toString()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 正文里的插图地址，顺序与 [插图] 占位一致 */
    public static List<String> extractImages(String html, String baseUrl) {
        List<String> out = new ArrayList<>();
        String body = contentBody(html);
        if (body == null) return out;
        Matcher m = ILLUS_OR_IMG.matcher(body);
        while (m.find()) {
            Matcher s = IMG_SRC.matcher(m.group());
            while (s.find()) {
                String u = Html.abs(baseUrl == null ? "" : baseUrl, s.group(1));
                if (isContentImage(u)) out.add(u);
            }
        }
        return out;
    }

    private static boolean isContentImage(String u) {
        if (u == null || u.length() < 8) return false;
        String low = u.toLowerCase();
        if (!low.startsWith("http")) return false;
        if (low.contains("blank.gif") || low.contains("spacer")) return false;
        return low.contains("/image/") || low.endsWith(".jpg") || low.endsWith(".jpeg")
                || low.endsWith(".png") || low.endsWith(".gif") || low.endsWith(".webp");
    }

    private static int countImgs(String s) {
        Matcher m = IMG_TAG.matcher(s);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    /** 从 div 内容起点往后找配对的 </div>，避免把页脚算进正文 */
    private static int matchingDivEnd(String html, int start) {
        int depth = 1;
        int i = start;
        while (i < html.length()) {
            int open = indexOfIgnoreCase(html, "<div", i);
            int close = indexOfIgnoreCase(html, "</div", i);
            if (close < 0) return -1;
            if (open >= 0 && open < close) {
                depth++;
                i = open + 4;
            } else {
                depth--;
                if (depth == 0) return close;
                i = close + 5;
            }
        }
        return -1;
    }

    private static int indexOfIgnoreCase(String s, String needle, int from) {
        int n = needle.length();
        for (int i = Math.max(0, from); i + n <= s.length(); i++) {
            if (s.regionMatches(true, i, needle, 0, n)) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------------ 登录

    public static boolean hasCookie() {
        String c = App.prefs.getCookie();
        return c != null && c.trim().length() > 0;
    }

    public static boolean verifyLogin() {
        if (!hasCookie()) return false;
        try {
            Http.Resp r = Http.get(base() + "/index.php", base() + "/", 8000, 12000);
            if (r.code != 200) return false;
            String t = r.text;
            return t.contains("logout.php") || t.contains("退出") || t.contains("我的书架");
        } catch (Exception e) {
            return false;
        }
    }

    public static String loginUrl() {
        return base() + "/login.php";
    }

    /** 搜索结果页地址（供浏览器兜底检索复用登录态） */
    public static String searchUrl(String keyword) {
        return searchUrl(keyword, "articlename");
    }

    public static String searchUrl(String keyword, String type) {
        try {
            return base() + "/modules/article/search.php?searchtype=" + type + "&searchkey="
                    + URLEncoder.encode(keyword == null ? "" : keyword, "GBK");
        } catch (Exception e) {
            return base() + "/modules/article/search.php";
        }
    }
}
