package com.example.aijia.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.example.aijia.AijiaApp;
import com.example.aijia.R;
import com.example.aijia.api.Device;
import com.example.aijia.api.DeviceGroup;
import com.example.aijia.auth.SessionManager;
import com.example.aijia.util.Tasks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 我的分组：查询/创建分组，点分组进入分屏预览 */
public class GroupsActivity extends Activity {
    private SessionManager session;
    private final List<DeviceGroup> groups = new ArrayList<>();
    private final List<Device> devices = new ArrayList<>();
    private final Map<String, Device> deviceByMac = new HashMap<>();
    private GroupAdapter adapter;
    private ListView listGroups;
    private TextView tvEmpty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_groups);
        session = ((AijiaApp) getApplication()).getSession();
        listGroups = findViewById(R.id.listGroups);
        tvEmpty = findViewById(R.id.tvEmpty);
        adapter = new GroupAdapter();
        listGroups.setAdapter(adapter);

        ((ImageButton) findViewById(R.id.btnBack)).setOnClickListener(v -> finish());
        findViewById(R.id.btnRefresh).setOnClickListener(v -> loadAll());
        findViewById(R.id.btnAddGroup).setOnClickListener(v -> showCreateDialog());

        loadAll();
    }

    /** 同时拉取设备与分组，设备用于展示名称及分屏预览 */
    private void loadAll() {
        Tasks.run(session::getDevicesSafe, new Tasks.Callback<List<Device>>() {
            @Override public void onSuccess(List<Device> list) {
                devices.clear();
                deviceByMac.clear();
                for (Device d : list) { devices.add(d); deviceByMac.put(d.macId, d); }
                loadGroups();
            }
            @Override public void onError(Exception e) {
                Toast.makeText(GroupsActivity.this, "获取设备失败：" + msg(e), Toast.LENGTH_LONG).show();
                loadGroups();
            }
        });
    }

    private void loadGroups() {
        Tasks.run(() -> session.api().getDeviceGroups(session.credentials().getPhone(),
                session.credentials().getVssToken()), new Tasks.Callback<List<DeviceGroup>>() {
            @Override public void onSuccess(List<DeviceGroup> list) {
                groups.clear();
                groups.addAll(list);
                adapter.notifyDataSetChanged();
                tvEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
            }
            @Override public void onError(Exception e) {
                tvEmpty.setText("分组加载失败：" + msg(e) + "\n点击右上角重试");
                tvEmpty.setVisibility(View.VISIBLE);
            }
        });
    }

    /** 创建分组：输入名称 + 勾选设备 */
    private void showCreateDialog() {
        if (devices.isEmpty()) {
            Toast.makeText(this, "暂无可选设备，请先在主页刷新设备", Toast.LENGTH_SHORT).show();
            return;
        }
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_create_group, null);
        EditText etName = view.findViewById(R.id.etGroupName);
        ListView listPick = view.findViewById(R.id.listPickDevices);
        final boolean[] checked = new boolean[devices.size()];
        String[] names = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) names[i] = devices.get(i).name;
        listPick.setAdapter(new android.widget.ArrayAdapter<String>(this,
                android.R.layout.simple_list_item_multiple_choice, names) {});
        listPick.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        listPick.setOnItemClickListener((parent, v, pos, id) -> checked[pos] = listPick.isItemChecked(pos));

        new AlertDialog.Builder(this)
                .setTitle("添加分组")
                .setView(view)
                .setPositiveButton("创建", (d, w) -> {
                    String name = etName.getText().toString().trim();
                    if (name.isEmpty()) { Toast.makeText(this, "请输入分组名称", Toast.LENGTH_SHORT).show(); return; }
                    final List<String> ids = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) ids.add(devices.get(i).macId);
                    final String gn = name;
                    Tasks.run(() -> {
                        session.api().createDeviceGroup(session.credentials().getPhone(), gn, ids,
                                session.credentials().getVssToken());
                        return true;
                    }, new Tasks.Callback<Boolean>() {
                        @Override public void onSuccess(Boolean ok) {
                            Toast.makeText(GroupsActivity.this, "分组已创建", Toast.LENGTH_SHORT).show();
                            loadGroups();
                        }
                        @Override public void onError(Exception e) {
                            Toast.makeText(GroupsActivity.this, "创建失败：" + msg(e), Toast.LENGTH_LONG).show();
                        }
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void openSplit(final DeviceGroup group) {
        if (group.deviceIds.isEmpty()) {
            Toast.makeText(this, "该分组还没有设备", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = new Intent(this, MultiViewActivity.class);
        intent.putExtra("title", group.groupName);
        intent.putStringArrayListExtra("macIds", new ArrayList<>(group.deviceIds));
        ArrayList<String> names = new ArrayList<>();
        for (String mac : group.deviceIds) {
            Device d = deviceByMac.get(mac);
            names.add(d == null ? mac : d.name);
        }
        intent.putStringArrayListExtra("names", names);
        startActivity(intent);
    }

    private class GroupAdapter extends BaseAdapter {
        @Override public int getCount() { return groups.size(); }
        @Override public Object getItem(int i) { return groups.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View convertView, ViewGroup parent) {
            View v = convertView;
            VH h;
            if (v == null) {
                v = LayoutInflater.from(GroupsActivity.this).inflate(R.layout.item_group, parent, false);
                h = new VH();
                h.name = v.findViewById(R.id.tvGroupName);
                h.count = v.findViewById(R.id.tvGroupCount);
                h.devs = v.findViewById(R.id.tvGroupDevices);
                h.split = (Button) v.findViewById(R.id.btnGroupSplit);
                v.setTag(h);
            } else h = (VH) v.getTag();

            final DeviceGroup g = groups.get(i);
            h.name.setText(g.groupName);
            h.count.setText("共 " + g.deviceIds.size() + " 台");
            StringBuilder sb = new StringBuilder();
            for (int j = 0; j < g.deviceIds.size(); j++) {
                if (j > 0) sb.append("\n");
                Device d = deviceByMac.get(g.deviceIds.get(j));
                sb.append("• ").append(d == null ? g.deviceIds.get(j) : d.name);
            }
            h.devs.setText(sb.length() == 0 ? "暂无设备" : sb.toString());
            h.split.setOnClickListener(x -> openSplit(g));
            return v;
        }
    }

    static class VH {
        TextView name, count, devs;
        Button split;
    }

    private static String msg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }
}
