package com.wenku8.reader.model;

import java.util.ArrayList;
import java.util.List;

public class Volume {
    public String title;
    public List<Chapter> chapters = new ArrayList<>();

    public Volume(String title) {
        this.title = title;
    }

    public int selectedCount() {
        int n = 0;
        for (Chapter c : chapters) if (c.selected) n++;
        return n;
    }

    public boolean allSelected() {
        if (chapters.isEmpty()) return false;
        for (Chapter c : chapters) if (!c.selected) return false;
        return true;
    }
}
