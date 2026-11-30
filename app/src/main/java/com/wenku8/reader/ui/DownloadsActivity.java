package com.wenku8.reader.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ListView;
import android.widget.TextView;

import com.wenku8.reader.R;
import com.wenku8.reader.dl.DownloadService;
import com.wenku8.reader.model.DownloadRecord;
import com.wenku8.reader.util.Records;

import java.util.List;

public class DownloadsActivity extends Activity {

    private RecordAdapter adapter;
    private ListView list;
    private View empty;
    private TextView stat;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_downloads);

        list = findViewById(R.id.list);
        empty = findViewById(R.id.empty);
        stat = findViewById(R.id.tv_stat);
        adapter = new RecordAdapter(this);
        adapter.setOnRetry(new RecordAdapter.OnRetry() {
            @Override
            public void onRetry(DownloadRecord r) {
                RecordActions.retryFailed(DownloadsActivity.this, r, new Runnable() {
                    @Override
                    public void run() {
                        refresh();
                    }
                });
            }
        });
        list.setAdapter(adapter);

        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_clear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClear();
            }
        });
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                showMenu(adapter.getItem(position));
            }
        });
        refresh();
    }

    private void refresh() {
        List<DownloadRecord> listData = Records.all(this);
        adapter.setData(listData);
        int done = 0;
        for (DownloadRecord r : listData) {
            if (DownloadRecord.DONE.equals(r.status)) done++;
        }
        stat.setText(done + " / " + listData.size() + " 本");
        empty.setVisibility(listData.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void showMenu(final DownloadRecord r) {
        RecordActions.showMenu(this, r, new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        });
    }

    private void confirmClear() {
        new AlertDialog.Builder(this, R.style.DialogTheme)
                .setTitle("清空下载记录")
                .setMessage("只清除记录列表，已经下载的 TXT 文件不会被删除。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        Records.clearFinished(DownloadsActivity.this);
                        refresh();
                    }
                })
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter f = new IntentFilter(DownloadService.ACTION_UPDATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, f);
        }
        refresh();
    }

    @Override
    protected void onPause() {
        try {
            unregisterReceiver(receiver);
        } catch (Exception ignored) {
        }
        super.onPause();
    }
}
