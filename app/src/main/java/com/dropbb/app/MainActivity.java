package com.dropbb.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements DropServer.OnFileReceivedListener {

    private DropServer server;
    private TextView btnServerToggle, tvServerUrl, tvEmpty, tvFooterInfo, btnRefresh;
    private TextView tabReceived, tabMusic, tabPictures, tabAll;
    private ListView lvFiles;

    private String currentTab = "received";
    private String browseDir = "";
    private java.util.Stack<String> dirStack = new java.util.Stack<String>();
    private List<File> fileList = new ArrayList<File>();
    private FileAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        btnServerToggle = (TextView) findViewById(R.id.btnServerToggle);
        tvServerUrl = (TextView) findViewById(R.id.tvServerUrl);
        tvEmpty = (TextView) findViewById(R.id.tvEmpty);
        tvFooterInfo = (TextView) findViewById(R.id.tvFooterInfo);
        btnRefresh = (TextView) findViewById(R.id.btnRefresh);
        tabReceived = (TextView) findViewById(R.id.tabReceived);
        tabMusic = (TextView) findViewById(R.id.tabMusic);
        tabPictures = (TextView) findViewById(R.id.tabPictures);
        tabAll = (TextView) findViewById(R.id.tabAll);
        lvFiles = (ListView) findViewById(R.id.lvFiles);

        adapter = new FileAdapter();
        lvFiles.setAdapter(adapter);

        server = new DropServer(this, this);
        startServer();

        btnServerToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleServer(); }
        });

        btnRefresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { refreshAll(); }
        });

        tabReceived.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { selectTab("received"); }
        });
        tabMusic.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { selectTab("music"); }
        });
        tabPictures.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { selectTab("pictures"); }
        });
        tabAll.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { selectTab("all"); }
        });

        lvFiles.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int pos, long id) {
                if (pos >= 0 && pos < fileList.size()) {
                    File clicked = fileList.get(pos);
                    if (clicked == null) {
                        // ".." up entry
                        browseDir = dirStack.isEmpty() ? "" : dirStack.pop();
                        loadFiles();
                    } else if (clicked.isDirectory()) {
                        dirStack.push(browseDir);
                        browseDir = clicked.getAbsolutePath();
                        loadFiles();
                    } else {
                        openFile(clicked);
                    }
                }
            }
        });

        lvFiles.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            public boolean onItemLongClick(AdapterView<?> parent, View view, int pos, long id) {
                if (pos >= 0 && pos < fileList.size()) {
                    confirmDelete(fileList.get(pos));
                    return true;
                }
                return false;
            }
        });

        FontHelper.apply(findViewById(R.id.rootView), this);
        refreshAll();
    }

    private void startServer() {
        try {
            server.start();
            btnServerToggle.setText("● LIVE :" + server.getPort());
            btnServerToggle.setTextColor(0xFFF2F2F2);
        } catch (Exception e) {
            btnServerToggle.setText("○ ERROR");
            btnServerToggle.setTextColor(0xFFEF4444);
            Toast.makeText(this, "server error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void toggleServer() {
        if (server.isRunning()) {
            server.stop();
            btnServerToggle.setText("○ STOPPED");
            btnServerToggle.setTextColor(0xFF808086);
        } else {
            startServer();
        }
        updateNetworkInfo();
    }

    private void selectTab(String tab) {
        currentTab = tab;
        if (!"all".equals(tab)) {
            browseDir = "";
            dirStack.clear();
        }
        tabReceived.setTextColor("received".equals(tab) ? 0xFFF2F2F2 : 0xFF808086);
        tabMusic.setTextColor("music".equals(tab) ? 0xFFF2F2F2 : 0xFF808086);
        tabPictures.setTextColor("pictures".equals(tab) ? 0xFFF2F2F2 : 0xFF808086);
        tabAll.setTextColor("all".equals(tab) ? 0xFFF2F2F2 : 0xFF808086);
        loadFiles();
    }

    private void refreshAll() {
        updateNetworkInfo();
        loadFiles();
    }

    private void updateNetworkInfo() {
        List<NetworkHelper.NetEndpoint> eps = NetworkHelper.getLocalIPv4Addresses();
        if (eps.isEmpty()) {
            tvServerUrl.setText("no link — connect Bluetooth Tethering or Wi-Fi");
            tvServerUrl.setTextColor(0xFF808086);
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < eps.size(); i++) {
                NetworkHelper.NetEndpoint ep = eps.get(i);
                if (i > 0) sb.append("\n");
                sb.append("http://").append(ep.ip).append(":").append(server.getPort())
                  .append("  (").append(ep.iface).append(")");
            }
            tvServerUrl.setText(sb.toString());
            tvServerUrl.setTextColor(0xFFFFFFFF);
        }
    }

    private void loadFiles() {
        if ("all".equals(currentTab)) {
            List<File> items = DropServer.getDirectoryListing(browseDir);
            fileList = new ArrayList<File>();
            if (!browseDir.isEmpty()) {
                fileList.add(null); // ".." up row
            }
            fileList.addAll(items);
            tvFooterInfo.setText(browseDir.isEmpty() ? "storage roots (internal + SD)" : browseDir);
        } else {
            fileList = DropServer.getFilesForTab(currentTab);
            tvFooterInfo.setText(fileList.size() + " files · /sdcard/DropBB");
        }
        adapter.notifyDataSetChanged();
        if (fileList.isEmpty()) {
            tvEmpty.setVisibility(View.VISIBLE);
            lvFiles.setVisibility(View.GONE);
        } else {
            tvEmpty.setVisibility(View.GONE);
            lvFiles.setVisibility(View.VISIBLE);
        }
    }

    private void openFile(File f) {
        try {
            String lower = f.getName().toLowerCase(Locale.US);
            String mime = "*/*";
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".gif")) mime = "image/*";
            else if (lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".flac")) mime = "audio/*";
            else if (lower.endsWith(".mp4") || lower.endsWith(".mov")) mime = "video/*";
            else if (lower.endsWith(".pdf")) mime = "application/pdf";

            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.fromFile(f), mime);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "saved at: " + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
        }
    }

    private void confirmDelete(final File f) {
        new AlertDialog.Builder(this)
                .setTitle("delete file?")
                .setMessage(f.getName())
                .setPositiveButton("delete", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        if (f.delete()) loadFiles();
                    }
                })
                .setNegativeButton("cancel", null)
                .show();
    }

    @Override
    public void onFileReceived(final String fileName, final String savedPath) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, "received: " + fileName, Toast.LENGTH_SHORT).show();
                loadFiles();
            }
        });
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && "all".equals(currentTab) && !browseDir.isEmpty()) {
            browseDir = dirStack.isEmpty() ? "" : dirStack.pop();
            loadFiles();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_R) {
            refreshAll();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_S) {
            toggleServer();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (server != null) server.stop();
    }

    private class FileAdapter extends BaseAdapter {
        @Override public int getCount() { return fileList.size(); }
        @Override public Object getItem(int pos) { return fileList.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            if (convertView == null) {
                convertView = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_file, parent, false);
            }
            File f = fileList.get(pos);
            TextView tvName = (TextView) convertView.findViewById(R.id.tvFileName);
            TextView tvMeta = (TextView) convertView.findViewById(R.id.tvFileMeta);
            if (f == null) {
                tvName.setText(".. [up]");
                tvMeta.setText("parent folder");
            } else if (f.isDirectory()) {
                String label = ("all".equals(currentTab) && browseDir.isEmpty())
                        ? DropServer.getStorageLabel(f) : f.getName();
                tvName.setText("[dir] " + label);
                tvMeta.setText("folder");
            } else {
                tvName.setText(f.getName());
                tvMeta.setText(DropServer.formatSize(f.length()) + " · " + f.getParentFile().getName());
            }
            FontHelper.apply(convertView, MainActivity.this);
            return convertView;
        }
    }
}
