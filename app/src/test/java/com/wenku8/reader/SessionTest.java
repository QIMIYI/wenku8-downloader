package com.wenku8.reader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.webkit.CookieManager;

import com.wenku8.reader.util.Session;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 登录态持久化：站点默认下发 session cookie，进程一退就丢，
 * 这几条用例锁住「存下来 / 写回去 / 吸收刷新 / 退出清理」四条路径。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SessionTest {

    @Before
    public void setUp() {
        App.prefs.setCookie("");
    }

    @Test
    public void snapshotSavesBrowserCookieToPrefs() {
        CookieManager cm = CookieManager.getInstance();
        cm.setCookie("https://www.wenku8.com/", "jieqiUserInfo=snap1; Path=/");

        String merged = Session.snapshot();

        assertTrue("应合并出 cookie", merged.contains("jieqiUserInfo=snap1"));
        assertEquals("快照要写进本地配置", merged, App.prefs.getCookie());
    }

    @Test
    public void longLivedCookieLineCarriesExpiry() {
        // 不带过期时间的会被浏览器当成 session cookie，进程一退就没了
        String line = Session.line("jieqiUserInfo", "abc");
        assertTrue("要有一年的 Max-Age", line.contains("Max-Age=" + Session.MAX_AGE));
        assertTrue("部分机型不认 Max-Age，要补 Expires", line.contains("Expires="));
        assertTrue(line.contains("Path=/"));
        assertTrue(line.startsWith("jieqiUserInfo=abc"));
    }

    @Test
    public void restorePutsStoredCookieIntoEmptyBrowser() {
        App.prefs.setCookie("jieqiUserInfo=stored1; jieqiUserName=tester");
        CookieManager cm = CookieManager.getInstance();

        Session.restore();

        String ck = cm.getCookie("https://www.wenku8.cc/");
        assertTrue("本地 cookie 应写回浏览器", ck != null && ck.contains("jieqiUserInfo=stored1"));
        assertTrue("用户名也要一起恢复", ck.contains("jieqiUserName=tester"));
    }

    @Test
    public void restoreKeepsNewerBrowserCookie() {
        App.prefs.setCookie("jieqiUserInfo=old");
        CookieManager cm = CookieManager.getInstance();
        cm.setCookie("https://www.wenku8.com/", "jieqiUserInfo=newer; Path=/");

        Session.restore();

        String ck = cm.getCookie("https://www.wenku8.com/");
        assertTrue("该域已有 cookie 时不能被旧值覆盖", ck.contains("jieqiUserInfo=newer"));
        assertFalse(ck.contains("jieqiUserInfo=old"));
    }

    @Test
    public void absorbRefreshesCookieFromSetCookieHeader() {
        App.prefs.setCookie("jieqiUserInfo=keep; jieqiVisitInfo=old");

        Map<String, List<String>> headers = new LinkedHashMap<>();
        headers.put("Set-Cookie", Arrays.asList(
                "jieqiVisitInfo=fresh; path=/",
                "PHPSESSID=abc123; path=/"));

        Session.absorb(headers);

        String saved = App.prefs.getCookie();
        assertTrue(saved.contains("jieqiVisitInfo=fresh"));
        assertTrue(saved.contains("PHPSESSID=abc123"));
        assertTrue("没被刷新的项要保留", saved.contains("jieqiUserInfo=keep"));
        assertFalse(saved.contains("jieqiVisitInfo=old"));
    }

    @Test
    public void absorbHonoursServerDelete() {
        App.prefs.setCookie("jieqiUserInfo=keep; jieqiUserName=gone");

        Map<String, List<String>> headers = new LinkedHashMap<>();
        headers.put("Set-Cookie", Arrays.asList("jieqiUserName=; Max-Age=0; path=/"));

        Session.absorb(headers);

        String saved = App.prefs.getCookie();
        assertFalse("服务端要求删除时应移除", saved.contains("jieqiUserName"));
        assertTrue(saved.contains("jieqiUserInfo=keep"));
    }

    @Test
    public void clearWipesLocalCookie() {
        App.prefs.setCookie("jieqiUserInfo=bye; jieqiUserName=tester");

        Session.clear();

        assertEquals("退出登录后本地不应残留", "", App.prefs.getCookie());
    }
}
