package com.wenku8.reader;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.wenku8.reader.net.Wenku8Client;
import com.wenku8.reader.ui.BookActivity;
import com.wenku8.reader.ui.LoginActivity;
import com.wenku8.reader.ui.MainActivity;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/**
 * 冒烟测试：三个页面能正常 inflate、findViewById 不空、生命周期不崩溃。
 * 这里不联网，只验证 Android 运行时层面的接线。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SmokeTest {

    @Test
    public void mainActivityInflates() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().get();
        assertNotNull(a);
        assertNotNull(a.findViewById(R.id.browser_slot));
        assertNotNull(a.findViewById(R.id.et_search));
        assertNotNull(a.findViewById(R.id.btn_search));
        assertNotNull(a.findViewById(R.id.list_search));
        View slot = a.findViewById(R.id.browser_slot);
        assertTrue("browser_slot 必须是容器", slot instanceof ViewGroup);
        c.pause().stop().destroy();
    }

    @Test
    public void bookActivityInflates() {
        android.content.Intent i = new android.content.Intent(
                org.robolectric.RuntimeEnvironment.getApplication(), BookActivity.class);
        i.putExtra("url", "https://www.wenku8.cc/book/4340.htm");
        i.putExtra("title", "测试书名");
        ActivityController<BookActivity> c = Robolectric.buildActivity(BookActivity.class, i);
        BookActivity a = c.create().start().resume().get();
        assertNotNull(a);
        assertNotNull(a.findViewById(R.id.browser_slot));
        assertNotNull(a.findViewById(R.id.img_cover));
        assertNotNull(a.findViewById(R.id.tv_book_title));
        TextView t = a.findViewById(R.id.tv_book_title);
        assertTrue(t.getText().toString().contains("测试书名"));
        c.pause().stop().destroy();
    }

    @Test
    public void loginActivityInflates() {
        ActivityController<LoginActivity> c = Robolectric.buildActivity(LoginActivity.class);
        LoginActivity a = c.create().start().resume().get();
        assertNotNull(a);
        assertNotNull(a.findViewById(R.id.web));
        c.pause().stop().destroy();
    }

    @Test
    public void siteConstantsSane() {
        assertTrue(Wenku8Client.CANDIDATES.length >= 2);
        assertTrue(Wenku8Client.CANDIDATES[0].startsWith("https://"));
        assertNotNull(Wenku8Client.base());
    }
}
