package com.wenku8.reader;

import android.app.Application;

import com.wenku8.reader.util.Prefs;

public class App extends Application {

    private static App instance;
    public static Prefs prefs;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        prefs = new Prefs(this);
    }

    public static App get() {
        return instance;
    }
}
