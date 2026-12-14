package com.example.aijia.api;

/** 摄像头设备（字段来自源码 queryList） */
public class Device {
    public final String macId;
    public final String name;
    public final int cloudStatus;
    public String jwtoken;
    public String baseUrl;
    /** 是否支持云台控制（queryList 的 functionConfig 中 functionId=1 且 switchKey=on） */
    public boolean supportPtz;

    public Device(String macId, String name, int cloudStatus, String jwtoken, String baseUrl) {
        this(macId, name, cloudStatus, jwtoken, baseUrl, false);
    }

    public Device(String macId, String name, int cloudStatus, String jwtoken, String baseUrl, boolean supportPtz) {
        this.macId = macId;
        this.name = name;
        this.cloudStatus = cloudStatus;
        this.jwtoken = jwtoken;
        this.baseUrl = baseUrl;
        this.supportPtz = supportPtz;
    }
}
