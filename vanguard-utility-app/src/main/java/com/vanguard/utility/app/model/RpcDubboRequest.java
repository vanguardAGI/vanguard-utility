package com.vanguard.utility.app.model;

public class RpcDubboRequest {
    private String applicationName;
    private String interfaceName;
    private String methodName;
    private String[] paramTypes;
    private Object[] params;
    private String dubboTag;
    private String group;
    private String version;
    private String url;
    private Integer timeoutMs;

    public String getApplicationName() {
        return applicationName;
    }

    public void setApplicationName(String applicationName) {
        this.applicationName = applicationName;
    }

    public String getInterfaceName() {
        return interfaceName;
    }

    public void setInterfaceName(String interfaceName) {
        this.interfaceName = interfaceName;
    }

    public String getMethodName() {
        return methodName;
    }

    public void setMethodName(String methodName) {
        this.methodName = methodName;
    }

    public String[] getParamTypes() {
        return paramTypes;
    }

    public void setParamTypes(String[] paramTypes) {
        this.paramTypes = paramTypes;
    }

    public Object[] getParams() {
        return params;
    }

    public void setParams(Object[] params) {
        this.params = params;
    }

    public String getDubboTag() {
        return dubboTag;
    }

    public void setDubboTag(String dubboTag) {
        this.dubboTag = dubboTag;
    }

    public String getGroup() { return group; }
    public void setGroup(String group) { this.group = group; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public Integer getTimeoutMs() { return timeoutMs; }
    public void setTimeoutMs(Integer timeoutMs) { this.timeoutMs = timeoutMs; }
}
