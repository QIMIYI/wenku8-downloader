package com.wenku8.reader.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.wenku8.reader.R;
import com.wenku8.reader.model.DownloadRecord;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class RecordAdapter extends BaseAdapter {

    public interface OnRetry {
        void onRetry(DownloadRecord r);
    }

    private final LayoutInflater inflater;
    private final List<DownloadRecord> data = new ArrayList<>();
    private OnRetry onRetry;

    public RecordAdapter(Context ctx) {
        this.inflater = LayoutInflater.from(ctx);
    }

    public void setOnRetry(OnRetry l) {
        this.onRetry = l;
    }

    public void setData(List<DownloadRecord> list) {
        data.clear();
        if (list != null) data.addAll(list);
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return data.size();
    }

    @Override
    public DownloadRecord getItem(int position) {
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
            convertView = inflater.inflate(R.layout.item_record, parent, false);
            h = new ViewHolder();
            h.index = convertView.findViewById(R.id.tv_index);
            h.state = convertView.findViewById(R.id.tv_state);
            h.book = convertView.findViewById(R.id.tv_book);
            h.info = convertView.findViewById(R.id.tv_info);
            h.failed = convertView.findViewById(R.id.tv_failed);
            h.retry = convertView.findViewById(R.id.btn_retry);
            h.pb = convertView.findViewById(R.id.pb);
            h.path = convertView.findViewById(R.id.tv_path);
            convertView.setTag(h);
        } else {
            h = (ViewHolder) convertView.getTag();
        }

        DownloadRecord r = data.get(position);
        h.index.setText(String.format(Locale.CHINA, "NO.%03d", data.size() - position));

        h.book.setText(r.title == null || r.title.length() == 0 ? "未命名" : r.title);
        String time = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                .format(new Date(r.time == 0 ? System.currentTimeMillis() : r.time));
        String info = time + " · " + r.total + " 章" + (r.epub ? " · EPUB" : "");
        if (r.message != null && r.message.length() > 0) info = info + " · " + r.message;
        h.info.setText(info);

        int color;
        String state;
        if (DownloadRecord.DONE.equals(r.status)) {
            state = "已完成";
            color = 0xFF3B665E;
            h.pb.setProgress(100);
        } else if (DownloadRecord.FAILED.equals(r.status)) {
            state = "失败";
            color = 0xFFA33A2E;
            h.pb.setProgress(r.progress());
        } else if (DownloadRecord.CANCELED.equals(r.status)) {
            state = "已取消";
            color = 0xFF8A8478;
            h.pb.setProgress(r.progress());
        } else {
            state = "下载中 " + r.progress() + "%";
            color = 0xFF7A4F2B;
            h.pb.setProgress(r.progress());
        }
        h.state.setText(state);
        h.state.setTextColor(color);

        String path;
        if (r.fileName != null && r.fileName.length() > 0) {
            path = r.dirName + " / " + r.fileName;
        } else if (r.dirName != null && r.dirName.length() > 0) {
            path = r.dirName + " / " + (r.title == null ? "" : r.title) + "（分章）";
        } else {
            path = "未指定保存位置";
        }
        h.path.setText(path);

        // 失败章节：直接列出是哪几章，右侧给一个「重试」按钮
        boolean failed = r.hasFailed();
        h.failed.setVisibility(failed ? View.VISIBLE : View.GONE);
        if (failed) {
            h.failed.setText(failedSummary(r));
        }
        boolean canRetry = r.canRetry() && !DownloadRecord.RUNNING.equals(r.status);
        h.retry.setVisibility(canRetry ? View.VISIBLE : View.GONE);
        if (canRetry) {
            h.retry.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (onRetry != null) onRetry.onRetry(r);
                }
            });
        } else {
            h.retry.setOnClickListener(null);
        }
        return convertView;
    }

    /** 「失败 3 章：第 12 章 xxx、第 13 章 xxx」——不用点开就能知道差哪几章 */
    private String failedSummary(DownloadRecord r) {
        StringBuilder sb = new StringBuilder();
        sb.append("失败 ").append(r.failedCount()).append(" 章：");
        int max = Math.min(r.failed.size(), 2);
        for (int i = 0; i < max; i++) {
            if (i > 0) sb.append("、");
            String t = r.failed.get(i).title;
            sb.append(t == null || t.length() == 0 ? "未命名章节" : t);
        }
        if (r.failedCount() > max) sb.append(" 等");
        String note = r.failed.get(0).note;
        if (note != null && note.length() > 0) sb.append("（").append(note).append("）");
        return sb.toString();
    }

    private static class ViewHolder {
        TextView index;
        TextView state;
        TextView book;
        TextView info;
        TextView failed;
        TextView retry;
        ProgressBar pb;
        TextView path;
    }
}
