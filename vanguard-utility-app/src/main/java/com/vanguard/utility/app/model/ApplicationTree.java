package com.vanguard.utility.app.model;

import java.util.ArrayList;
import java.util.List;

public class ApplicationTree {
    private String application;
    private List<InterfaceNode> interfaces;

    public ApplicationTree() {
        this.interfaces = new ArrayList<>();
    }

    public ApplicationTree(String application) {
        this.application = application;
        this.interfaces = new ArrayList<>();
    }

    public String getApplication() {
        return application;
    }

    public void setApplication(String application) {
        this.application = application;
    }

    public List<InterfaceNode> getInterfaces() {
        return interfaces;
    }

    public void setInterfaces(List<InterfaceNode> interfaces) {
        this.interfaces = interfaces;
    }

    public static class InterfaceNode {
        private String interfaceName;
        private List<MethodNode> methods;

        public InterfaceNode() {
            this.methods = new ArrayList<>();
        }

        public InterfaceNode(String interfaceName) {
            this.interfaceName = interfaceName;
            this.methods = new ArrayList<>();
        }

        public String getInterfaceName() {
            return interfaceName;
        }

        public void setInterfaceName(String interfaceName) {
            this.interfaceName = interfaceName;
        }

        public List<MethodNode> getMethods() {
            return methods;
        }

        public void setMethods(List<MethodNode> methods) {
            this.methods = methods;
        }
    }

    public static class MethodNode {
        private String methodName;
        private String returnType;
        private List<String> parameterTypes;

        public MethodNode() {
            this.parameterTypes = new ArrayList<>();
        }

        public MethodNode(String methodName) {
            this.methodName = methodName;
            this.parameterTypes = new ArrayList<>();
        }

        public String getMethodName() {
            return methodName;
        }

        public void setMethodName(String methodName) {
            this.methodName = methodName;
        }

        public String getReturnType() {
            return returnType;
        }

        public void setReturnType(String returnType) {
            this.returnType = returnType;
        }

        public List<String> getParameterTypes() {
            return parameterTypes;
        }

        public void setParameterTypes(List<String> parameterTypes) {
            this.parameterTypes = parameterTypes;
        }
    }
}
