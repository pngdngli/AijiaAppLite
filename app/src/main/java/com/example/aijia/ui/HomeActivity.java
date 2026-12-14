package com.example.aijia.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.example.aijia.AijiaApp;
import com.example.aijia.R;
import com.example.aijia.api.Device;
import com.example.aijia.api.PlaybackSegment;
import com.example.aijia.auth.SessionManager;
import com.example.aijia.util.Tasks;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 主页：底部导航「设备 / 回放 / 我的」，全原生实现 */
public class HomeActivity extends Activity {
    private SessionManager session;
    private final List<Device> devices = new ArrayList<>();
    private DeviceAdapter adapter;

    private static final int REQ_ADD_ACCOUNT = 42;

    private View pageDevices, pagePlayback, pageMe;
    private ListView listDevices;
    private TextView tvEmpty, tvAccount, tvMeAccount, tvDeviceId, tvVersion;
    private LinearLayout accountsContainer;
    private TextView tvAccountCount;
    private View tabDevices, tabPlayback, tabMe;
    private ImageView ivTabDevices, ivTabPlayback, ivTabMe;
    private TextView tvTabDevices, tvTabPlayback, tvTabMe;
    private int currentTab = 0;

    private Spinner spinnerPlaybackDevices, spinnerPlaybackDate;
    private ListView listPlaybackSegments;
    private TextView tvPlaybackHint, tvPlaybackEmpty;
    private final List<String> playbackDeviceNames = new ArrayList<>();
    private ArrayAdapter<String> playbackDeviceAdapter;
    private final List<String> playbackDateLabels = new ArrayList<>();
    private final List<Calendar> playbackDates = new ArrayList<>();
    private ArrayAdapter<String> playbackDateAdapter;
    private final List<PlaybackSegment> playbackSegments = new ArrayList<>();
    private PlaybackSegmentAdapter playbackAdapter;
    private final Calendar playbackCal = Calendar.getInstance();
    private final SimpleDateFormat playbackDayFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
    private final SimpleDateFormat playbackTimeFmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);
        session = ((AijiaApp) getApplication()).getSession();

        pageDevices = findViewById(R.id.pageDevices);
        pagePlayback = findViewById(R.id.pagePlayback);
        pageMe = findViewById(R.id.pageMe);
        listDevices = findViewById(R.id.listDevices);
        tvEmpty = findViewById(R.id.tvEmpty);
        tvAccount = findViewById(R.id.tvAccount);
        tvMeAccount = findViewById(R.id.tvMeAccount);
        tvDeviceId = findViewById(R.id.tvDeviceId);
        tvVersion = findViewById(R.id.tvVersion);
        accountsContainer = findViewById(R.id.accountsContainer);
        tvAccountCount = findViewById(R.id.tvAccountCount);

        tabDevices = findViewById(R.id.tabDevices);
        tabPlayback = findViewById(R.id.tabPlayback);
        tabMe = findViewById(R.id.tabMe);
        ivTabDevices = findViewById(R.id.ivTabDevices);
        ivTabPlayback = findViewById(R.id.ivTabPlayback);
        ivTabMe = findViewById(R.id.ivTabMe);
        tvTabDevices = findViewById(R.id.tvTabDevices);
        tvTabPlayback = findViewById(R.id.tvTabPlayback);
        tvTabMe = findViewById(R.id.tvTabMe);

        listPlaybackSegments = findViewById(R.id.listPlaybackSegments);
        View playbackHeader = LayoutInflater.from(this).inflate(R.layout.header_playback_filter,
                listPlaybackSegments, false);
        listPlaybackSegments.addHeaderView(playbackHeader, null, false);
        spinnerPlaybackDevices = playbackHeader.findViewById(R.id.spinnerPlaybackDevices);
        spinnerPlaybackDate = playbackHeader.findViewById(R.id.spinnerPlaybackDate);
        tvPlaybackHint = findViewById(R.id.tvPlaybackHint);
        tvPlaybackEmpty = findViewById(R.id.tvPlaybackEmpty);

        String phone = maskPhone(session.credentials().getPhone());
        tvAccount.setText("账号 " + phone);
        tvMeAccount.setText(phone);
        String did = session.credentials().getDeviceId();
        tvDeviceId.setText(did.length() > 18 ? did.substring(0, 18) + "…" : did);
        try {
            tvVersion.setText(getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (Exception e) { tvVersion.setText("V1.0-Beta"); }

        adapter = new DeviceAdapter();
        listDevices.setAdapter(adapter);

        playbackDeviceAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, playbackDeviceNames);
        playbackDeviceAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerPlaybackDevices.setAdapter(playbackDeviceAdapter);
        playbackAdapter = new PlaybackSegmentAdapter();
        listPlaybackSegments.setAdapter(playbackAdapter);
        initPlaybackDates();

        spinnerPlaybackDevices.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (currentTab == 1) loadPlaybackSegments();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        tabDevices.setOnClickListener(v -> switchTab(0));
        tabPlayback.setOnClickListener(v -> switchTab(1));
        tabMe.setOnClickListener(v -> switchTab(2));
        findViewById(R.id.btnLogout).setOnClickListener(v -> confirmLogout());
        findViewById(R.id.btnAddAccount).setOnClickListener(v -> addAccount());

        refreshAccountList();
        int startTab = getIntent().getIntExtra("tab", 0);
        if (startTab < 0 || startTab > 2) startTab = 0;
        switchTab(startTab);
        loadDevices();
    }

    /**
     * 从直播/回放播放页点底部 Tab 返回时，Activity 以 CLEAR_TOP|SINGLE_TOP 复用，
     * 不会走 onCreate，tab 参数只在这里到达。不处理会导致第一次点击被丢弃、需点两次。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        int tab = intent.getIntExtra("tab", -1);
        if (tab >= 0 && tab <= 2) switchTab(tab);
    }

    private void switchTab(int tab) {
        currentTab = tab;
        pageDevices.setVisibility(tab == 0 ? View.VISIBLE : View.GONE);
        pagePlayback.setVisibility(tab == 1 ? View.VISIBLE : View.GONE);
        pageMe.setVisibility(tab == 2 ? View.VISIBLE : View.GONE);

        int active = getResources().getColor(R.color.colorPrimary);
        int inactive = getResources().getColor(R.color.nav_unselected);
        ivTabDevices.setColorFilter(tab == 0 ? active : inactive);
        tvTabDevices.setTextColor(tab == 0 ? active : inactive);
        ivTabPlayback.setColorFilter(tab == 1 ? active : inactive);
        tvTabPlayback.setTextColor(tab == 1 ? active : inactive);
        ivTabMe.setColorFilter(tab == 2 ? active : inactive);
        tvTabMe.setTextColor(tab == 2 ? active : inactive);

        if (tab == 1) {
            if (devices.isEmpty()) loadDevices();
            else loadPlaybackSegments();
        }
    }

    private void loadDevices() {
        Tasks.run(session::getDevicesSafe, new Tasks.Callback<List<Device>>() {
            @Override public void onSuccess(List<Device> list) {
                devices.clear();
                devices.addAll(list);
                adapter.notifyDataSetChanged();
                tvEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
                refreshPlaybackDeviceList();
            }
            @Override public void onError(Exception e) {
                String m = e.getMessage();
                Toast.makeText(HomeActivity.this, "获取设备失败：" + (m == null ? e.getClass().getSimpleName() : m),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private void refreshPlaybackDeviceList() {
        playbackDeviceNames.clear();
        for (Device d : devices) playbackDeviceNames.add(d.name);
        playbackDeviceAdapter.notifyDataSetChanged();
        if (!devices.isEmpty()) spinnerPlaybackDevices.setSelection(0, true);
        else {
            playbackSegments.clear();
            playbackAdapter.notifyDataSetChanged();
            tvPlaybackHint.setText("没有可用设备");
            tvPlaybackEmpty.setVisibility(View.VISIBLE);
        }
    }

    /** 最近 30 天日期下拉，选好后按该日期加载回放时段。 */
    private void initPlaybackDates() {
        playbackDateLabels.clear();
        playbackDates.clear();
        Calendar base = Calendar.getInstance();
        base.set(Calendar.HOUR_OF_DAY, 0);
        base.set(Calendar.MINUTE, 0);
        base.set(Calendar.SECOND, 0);
        base.set(Calendar.MILLISECOND, 0);
        for (int i = 0; i < 30; i++) {
            Calendar day = (Calendar) base.clone();
            day.add(Calendar.DAY_OF_MONTH, -i);
            String d = playbackDayFmt.format(day.getTime());
            playbackDateLabels.add(i == 0 ? "今天 " + d : (i == 1 ? "昨天 " + d : d));
            playbackDates.add(day);
        }
        playbackCal.setTimeInMillis(playbackDates.get(0).getTimeInMillis());
        playbackDateAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, playbackDateLabels);
        playbackDateAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerPlaybackDate.setAdapter(playbackDateAdapter);
        spinnerPlaybackDate.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= playbackDates.size()) return;
                playbackCal.setTimeInMillis(playbackDates.get(position).getTimeInMillis());
                if (currentTab == 1) loadPlaybackSegments();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });
    }

    private void loadPlaybackSegments() {
        if (devices.isEmpty()) return;
        int pos = spinnerPlaybackDevices.getSelectedItemPosition();
        if (pos < 0 || pos >= devices.size()) return;
        Device dev = devices.get(pos);
        long startSec = playbackCal.getTimeInMillis() / 1000;
        long endSec = startSec + 86400;
        tvPlaybackHint.setText("加载中...");
        Tasks.run(() -> session.api().getPlaybackChannels(dev.macId, startSec, endSec,
                session.credentials().getVssToken()), new Tasks.Callback<List<PlaybackSegment>>() {
            @Override public void onSuccess(List<PlaybackSegment> list) {
                playbackSegments.clear();
                playbackSegments.addAll(list);
                playbackAdapter.notifyDataSetChanged();
                tvPlaybackHint.setText(list.isEmpty() ? "当天暂无云录像" : "共 " + list.size() + " 段录像 · 点击播放");
                tvPlaybackEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
            }
            @Override public void onError(Exception e) {
                String m = e.getMessage();
                tvPlaybackHint.setText("回放列表获取失败");
                Toast.makeText(HomeActivity.this, "获取回放失败：" + (m == null ? e.getClass().getSimpleName() : m),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    // ---------- 多账号 ----------
    private void refreshAccountList() {
        accountsContainer.removeAllViews();
        List<String> accounts = session.listAccounts();
        tvAccountCount.setText("已保存 " + accounts.size() + " 个账号");
        String current = session.currentAccount();
        for (int i = 0; i < accounts.size(); i++) {
            final String p = accounts.get(i);
            boolean isCurrent = p.equals(current);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(12), 0, dp(12));

            TextView label = new TextView(this);
            label.setText(maskPhone(p) + (isCurrent ? "  （当前）" : ""));
            label.setTextSize(14f);
            label.setTextColor(getResources().getColor(
                    isCurrent ? R.color.colorPrimary : R.color.text_primary));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            label.setLayoutParams(lp);
            row.addView(label);

            Button btn = new Button(this);
            btn.setText(isCurrent ? "使用中" : "切换");
            btn.setTextSize(11f);
            btn.setAllCaps(false);
            btn.setMinimumWidth(0);
            btn.setMinimumHeight(0);
            btn.setPadding(dp(10), dp(2), dp(10), dp(2));
            btn.setBackgroundResource(isCurrent ? R.drawable.bg_btn_outline : R.drawable.bg_btn_primary);
            btn.setTextColor(getResources().getColor(
                    isCurrent ? R.color.text_hint : R.color.white));
            btn.setEnabled(!isCurrent);
            btn.setOnClickListener(v -> confirmSwitchAccount(p));
            row.addView(btn);

            // 长按整行移除账号
            row.setOnLongClickListener(v -> { confirmRemoveAccount(p); return true; });
            accountsContainer.addView(row);

            // 列表式：账号之间加横线分隔（最后一行不加）
            if (i < accounts.size() - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(getResources().getColor(R.color.divider));
                divider.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1));
                accountsContainer.addView(divider);
            }
        }
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private void confirmSwitchAccount(String phone) {
        if (phone.equals(session.currentAccount())) {
            Toast.makeText(this, "当前已在使用该账号", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("切换账号")
                .setMessage("切换到账号 " + maskPhone(phone) + "？设备列表将重新加载。")
                .setPositiveButton("切换", (d, w) -> {
                    if (session.switchAccount(phone)) {
                        afterAccountChanged();
                        Toast.makeText(this, "已切换到 " + maskPhone(phone), Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "切换失败，请重试", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmRemoveAccount(String phone) {
        new AlertDialog.Builder(this)
                .setTitle("移除账号")
                .setMessage("移除本机保存的账号 " + maskPhone(phone) + "？\n仅删除本机登录凭据，不会影响服务端数据。")
                .setPositiveButton("移除", (d, w) -> {
                    boolean hasRemaining = session.removeAccount(phone);
                    if (!hasRemaining || !session.isLoggedIn()) {
                        Intent i = new Intent(HomeActivity.this, LoginActivity.class);
                        i.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                        finish();
                    } else {
                        afterAccountChanged();
                        Toast.makeText(this, "账号已移除", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void addAccount() {
        Intent i = new Intent(this, LoginActivity.class);
        i.putExtra("addAccount", true);
        startActivityForResult(i, REQ_ADD_ACCOUNT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ADD_ACCOUNT && resultCode == RESULT_OK) {
            afterAccountChanged();
            Toast.makeText(this, "账号已添加并切换", Toast.LENGTH_SHORT).show();
        }
    }

    /** 账号变化后：刷新头部账号、账号列表，并重新拉取设备与回放数据 */
    private void afterAccountChanged() {
        String phone = maskPhone(session.credentials().getPhone());
        tvAccount.setText("账号 " + phone);
        tvMeAccount.setText(phone);
        String did = session.credentials().getDeviceId();
        tvDeviceId.setText(did.length() > 18 ? did.substring(0, 18) + "…" : did);
        refreshAccountList();
        devices.clear();
        adapter.notifyDataSetChanged();
        playbackSegments.clear();
        playbackAdapter.notifyDataSetChanged();
        tvEmpty.setVisibility(View.VISIBLE);
        loadDevices();
    }

    private void confirmLogout() {
        new AlertDialog.Builder(this)
                .setTitle("退出登录")
                .setMessage("退出后将清除本机保存的所有账号凭据，下次需重新扫码。确定退出吗？")
                .setPositiveButton("确定", (d, w) -> {
                    session.logout();
                    Intent i = new Intent(HomeActivity.this, LoginActivity.class);
                    i.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static String maskPhone(String p) {
        if (p.length() >= 7) return p.substring(0, 3) + "****" + p.substring(p.length() - 4);
        return p.isEmpty() ? "未登录" : p;
    }

    // ---------- 设备列表 ----------
    private class DeviceAdapter extends BaseAdapter {
        @Override public int getCount() { return devices.size(); }
        @Override public Object getItem(int i) { return devices.get(i); }
        @Override public long getItemId(int i) { return i; }

        static class VH {
            TextView name, mac, status;
        }

        @Override public View getView(int i, View convertView, ViewGroup parent) {
            View v = convertView;
            VH h;
            if (v == null) {
                v = LayoutInflater.from(HomeActivity.this).inflate(R.layout.item_device, parent, false);
                h = new VH();
                h.name = v.findViewById(R.id.tvName);
                h.mac = v.findViewById(R.id.tvMac);
                h.status = v.findViewById(R.id.tvStatus);
                v.setTag(h);
            } else h = (VH) v.getTag();

            Device d = devices.get(i);
            h.name.setText(d.name);
            h.mac.setText("MAC: " + d.macId);
            if (d.cloudStatus == 1) {
                h.status.setText("● 云存在线");
                h.status.setTextColor(getResources().getColor(R.color.status_online));
            } else {
                h.status.setText("● 可实时查看");
                h.status.setTextColor(getResources().getColor(R.color.text_secondary));
            }
            v.setOnClickListener(x -> {
                Intent intent = new Intent(HomeActivity.this, LiveActivity.class);
                intent.putExtra("macId", d.macId);
                intent.putExtra("name", d.name);
                startActivity(intent);
            });
            return v;
        }
    }

    // ---------- 回放列表 ----------
    private class PlaybackSegmentAdapter extends BaseAdapter {
        @Override public int getCount() { return playbackSegments.size(); }
        @Override public Object getItem(int i) { return playbackSegments.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) v = LayoutInflater.from(HomeActivity.this).inflate(R.layout.item_segment, parent, false);
            PlaybackSegment s = playbackSegments.get(i);
            TextView label = v.findViewById(R.id.tvSegLabel);
            TextView range = v.findViewById(R.id.tvSegRange);
            label.setText(playbackTimeFmt.format(new Date(s.startSec * 1000)) + " - "
                    + playbackTimeFmt.format(new Date(s.endSec * 1000)));
            long seconds = Math.max(1L, s.endSec - s.startSec);
            String duration = seconds < 60L ? (seconds + " 秒") : ((seconds / 60L) + " 分钟");
            range.setText("时长约 " + duration + " · 点击回放");
            v.setOnClickListener(x -> openPlayback(devices.get(spinnerPlaybackDevices.getSelectedItemPosition()),
                    s.startSec, s.endSec));
            return v;
        }
    }

    private void openPlayback(Device d, long startSec, long endSec) {
        Intent intent = new Intent(HomeActivity.this, PlaybackActivity.class);
        intent.putExtra("macId", d.macId);
        intent.putExtra("name", d.name);
        if (endSec > startSec) {
            intent.putExtra("autoPlay", true);
            intent.putExtra("startSec", startSec);
            intent.putExtra("endSec", endSec);
        }
        startActivity(intent);
    }
}
