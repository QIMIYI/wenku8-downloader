package com.wenku8.reader.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import com.wenku8.reader.R;
import com.wenku8.reader.model.Book;
import com.wenku8.reader.util.ImageLoader;

import java.util.ArrayList;
import java.util.List;

public class SearchAdapter extends BaseAdapter {

    private final Context ctx;
    private final LayoutInflater inflater;
    private final List<Book> data = new ArrayList<>();

    public SearchAdapter(Context ctx) {
        this.ctx = ctx;
        this.inflater = LayoutInflater.from(ctx);
    }

    public void setData(List<Book> list) {
        data.clear();
        if (list != null) data.addAll(list);
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return data.size();
    }

    @Override
    public Book getItem(int position) {
        return data.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder h;
        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_search, parent, false);
            h = new ViewHolder();
            h.initial = convertView.findViewById(R.id.tv_initial);
            h.cover = convertView.findViewById(R.id.img_cover);
            h.title = convertView.findViewById(R.id.tv_title);
            h.author = convertView.findViewById(R.id.tv_author);
            h.meta = convertView.findViewById(R.id.tv_meta);
            convertView.setTag(h);
        } else {
            h = (ViewHolder) convertView.getTag();
        }

        Book b = data.get(position);
        h.title.setText(b.title);
        h.author.setText(b.author == null || b.author.length() == 0 ? "作者未知" : b.author);
        String meta = b.status == null || b.status.length() == 0 ? "轻小说" : b.status;
        h.meta.setText(meta);

        int color = Ui.colorFor(b.title);
        h.initial.setText(b.initial());
        h.initial.setBackground(Ui.roundRect(color, 5, ctx));

        // 有封面就异步加载，占位方块先顶着；加载失败保持方块，不闪空白
        if (b.cover != null && b.cover.length() > 0) {
            h.cover.setVisibility(View.INVISIBLE);
            ImageLoader.load(h.cover, b.cover, color);
        } else {
            h.cover.setTag(null);
            h.cover.setImageDrawable(null);
            h.cover.setVisibility(View.GONE);
        }
        return convertView;
    }

    private static class ViewHolder {
        TextView initial;
        ImageView cover;
        TextView title;
        TextView author;
        TextView meta;
    }
}
