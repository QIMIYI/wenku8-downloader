package com.wenku8.reader.model;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class Book {
    public String url = "";
    public String title = "";
    public String author = "";
    public String status = "";
    public String intro = "";
    public String cover = "";
    public List<Volume> volumes = new ArrayList<>();

    public int chapterCount() {
        int n = 0;
        for (Volume v : volumes) n += v.chapters.size();
        return n;
    }

    public int selectedCount() {
        int n = 0;
        for (Volume v : volumes) n += v.selectedCount();
        return n;
    }

    public void selectAll(boolean on) {
        for (Volume v : volumes) {
            for (Chapter c : v.chapters) c.selected = on;
        }
    }

    public List<Chapter> selectedChapters() {
        List<Chapter> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Volume v : volumes) {
            for (Chapter c : v.chapters) {
                if (c.selected && seen.add(c.url)) list.add(c);
            }
        }
        return list;
    }

    public String initial() {
        if (title == null || title.length() == 0) return "书";
        return title.substring(0, 1);
    }
}
