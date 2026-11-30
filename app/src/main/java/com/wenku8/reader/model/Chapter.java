package com.wenku8.reader.model;

public class Chapter {
    public String title;
    public String url;
    public boolean selected = true;
    /** 在整本书里的原始序号（0 开始），下载/重试时用它保证分章文件编号一致 */
    public int index = 0;
    /** 失败原因等备注，成功下载时为空 */
    public String note = "";

    public Chapter(String title, String url) {
        this.title = title;
        this.url = url;
    }

    public Chapter(String title, String url, int index) {
        this.title = title;
        this.url = url;
        this.index = index;
    }
}
