package com.example.aijia.api;

import java.util.ArrayList;
import java.util.List;

/** 设备分组（来自 fusion/deviceGroup/getDeviceGroups） */
public class DeviceGroup {
    public final String groupId;
    public final String groupName;
    public final List<String> deviceIds;

    public DeviceGroup(String groupId, String groupName, List<String> deviceIds) {
        this.groupId = groupId;
        this.groupName = groupName;
        this.deviceIds = deviceIds == null ? new ArrayList<>() : deviceIds;
    }
}
