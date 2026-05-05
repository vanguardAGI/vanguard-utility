# Vanguard Utility

Dubbo 微服务工具平台，提供泛化调用、服务元数据发现、Mock 规则管理等能力，帮助开发和测试人员通过 HTTP 与 Dubbo 服务交互，无需依赖 Java 接口类。

## 技术栈

| 组件 | 版本 |
|------|------|
| Java | 1.8 |
| Spring Boot | 2.6.3 |
| Apache Dubbo | 3.1.11 |
| MyBatis-Plus | 3.5.3.1 |
| Nacos | 服务注册与配置中心 |
| MySQL | 规则持久化 |
| Groovy | 3.0.19（Mock 脚本引擎） |
| Hutool | 5.8.21 |

## 架构

采用 COLA 分层架构：

```
start (启动模块)
  └── vanguard-utility-adapter (适配层：REST Controller)
        └── vanguard-utility-app (应用层：业务逻辑、服务、仓储)
              └── vanguard-utility-client (客户端层：Mock 接口契约、Dubbo Filter)
```

- **adapter** — HTTP 接口层，负责请求路由、参数校验、响应包装
- **app** — 核心业务逻辑，包括 Dubbo 泛化调用引擎、Nacos 元数据服务、Mock 规则管理、Groovy 脚本执行
- **client** — 对外发布的客户端 JAR，包含 `MockService` Dubbo 接口定义和 `MockDubboFilter`（消费端 SPI 拦截器），业务方引入即可零侵入启用 Mock

## 功能模块

### 1. Dubbo 泛化调用

通过 HTTP 调用任意 Dubbo 服务方法，无需引入服务接口 JAR。

**核心能力：**
- 指定 interfaceName、methodName、paramTypes、params 发起调用
- 支持 group、version、point-to-point URL、timeout 覆盖
- 支持 Dubbo tag 路由（`dubboTag` 字段）
- 自动重试：遇到 "No provider available" 时最多重试 3 次，指数退避
- 不健康服务缓存：标记失败服务，定期探活恢复
- 服务缓存：ConcurrentHashMap + TTL，避免重复创建 GenericService 引用

**端点：**

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/rpc/invoke` | 增强版调用（推荐） |
| POST | `/rpc/generic/invoke` | 旧版调用（向后兼容） |
| POST | `/rpc/invoke-async` | 异步调用（CompletableFuture） |
| POST | `/rpc/batch-invoke` | 批量调用 |

**请求示例：**

```json
POST /rpc/invoke
{
    "interfaceName": "com.example.UserService",
    "methodName": "getUserById",
    "paramTypes": ["java.lang.Long"],
    "params": [12345],
    "group": "prod",
    "version": "1.0.0",
    "timeoutMs": 5000
}
```

### 2. 服务元数据发现

从 Nacos 配置中心读取 Dubbo 服务元数据，生成接口-方法树结构。

**端点：**

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/rpc/schema` | 获取服务 Schema（方法列表 + 参数类型） |
| GET | `/rpc/methods` | 获取方法列表 |
| GET | `/rpc/method-params` | 获取方法参数详情 + 自动生成的示例值 |
| GET | `/rpc/application-tree` | 完整应用树（应用 → 接口 → 方法） |
| GET | `/rpc/application-tree/{application}` | 指定应用的树 |
| GET | `/rpc/application-tree/swagger` | Swagger 2.0 规范输出 |
| GET | `/rpc/providers` | 接口提供者信息 |

**参数示例自动生成：**
`DubboParameterExampleGenerator` 根据元数据中的参数类型自动生成示例 JSON，支持基本类型、String、List、Map、嵌套对象递归生成。

### 3. Mock 规则管理

MySQL 持久化的 Mock 规则管理，支持静态响应和 Groovy 动态脚本。

**数据模型（单表）：**

```sql
CREATE TABLE mock_rule (
    id              BIGINT       PRIMARY KEY AUTO_INCREMENT,
    project_id      VARCHAR(64)  NOT NULL,          -- 项目隔离
    name            VARCHAR(255) NOT NULL,           -- 规则名称
    scene           VARCHAR(128) NOT NULL,           -- 场景标识
    service_name    VARCHAR(256) NOT NULL,           -- Dubbo 接口全限定名
    method_name     VARCHAR(128) NOT NULL,           -- 方法名
    enable          TINYINT(1)   NOT NULL DEFAULT 1, -- 启用开关
    response_body   TEXT,                            -- 静态响应 JSON
    script_content  TEXT,                            -- Groovy 脚本
    script_type     VARCHAR(32)  DEFAULT 'groovy',
    delay_ms        INT          DEFAULT 0,          -- 模拟延迟
    throw_exception TINYINT(1)   DEFAULT 0,          -- 模拟抛异常
    tags            VARCHAR(1000),                   -- 标签 JSON 数组
    description     VARCHAR(512),
    create_user     VARCHAR(64),
    update_user     VARCHAR(64),
    create_time     DATETIME     DEFAULT CURRENT_TIMESTAMP,
    update_time     DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_scene_service_method (scene, service_name, method_name)
);
```

**匹配逻辑：**
1. 传入 `scene + serviceName + methodName` 精确匹配
2. 未命中则回退到 `default` 场景
3. 仍未命中则转发到外部 Mock 规则服务（`mock.rule.url`）

**执行优先级：**
1. `script_content` 有值 → 执行 Groovy 脚本
2. `response_body` 有值 → 返回静态 JSON
3. `throw_exception = true` → 消费端抛出异常
4. `delay_ms > 0` → 消费端延迟后返回

**Groovy 脚本上下文变量：**

```groovy
// 可用变量
params      // 方法入参 Object[]
paramTypes  // 参数类型全限定名 String[]
scene       // 场景名
serviceName // 接口名
methodName  // 方法名

// 示例：根据入参动态返回
if (params[0] == 1) {
    return [id: 1, name: "Alice", status: "active"]
}
if (params[0] > 100) {
    return null
}
return [id: params[0], name: "mock_user_" + params[0]]
```

**安全限制（Groovy 沙箱）：**
- 禁止 import、方法定义
- 黑名单类：File、Runtime、ProcessBuilder、System、Thread、ClassLoader、URL、Process
- 仅允许表达式、条件判断、循环、return 语句

**管理端点：**

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/mock/rule/scenes` | 场景列表（去重 + 规则数），支持 projectId 筛选 |
| GET | `/mock/rule/list` | 规则列表，支持 scene/projectId/serviceName/methodName 筛选 |
| GET | `/mock/rule/{id}` | 规则详情 |
| POST | `/mock/rule` | 新建规则（自动查重） |
| PUT | `/mock/rule/{id}` | 更新规则 |
| PUT | `/mock/rule/{id}/toggle` | 启用/禁用切换 |
| DELETE | `/mock/rule/{id}` | 删除规则 |

### 4. 透明 Mock 拦截（Dubbo Filter）

`MockDubboFilter` 是一个 Dubbo 消费端 SPI Filter，自动拦截所有消费端 Dubbo 调用，在发起真实调用前查询 Mock 规则。

**工作流程：**
1. 拦截 Dubbo 消费端调用
2. 跳过 `MockService` 自身（避免死循环）
3. 读取 `mock.scene`（从 invocation attachment 或 RpcContext）
4. 构建 `MockContext`，调用 `MockService.mock()`
5. 命中规则 → 返回 Mock 结果（支持延迟、异常模拟）
6. 未命中 → 继续真实调用

**消费端集成方式：**

```xml
<dependency>
    <groupId>com.vanguard.utility</groupId>
    <artifactId>vanguard-utility-client</artifactId>
    <version>1.0.2-SNAPSHOT</version>
</dependency>
```

引入依赖后 `MockDubboFilter` 通过 Dubbo SPI 自动激活（`@Activate`），无需修改业务代码。

**控制方式：**
- 设置 scene：`RpcContext.getContext().setAttachment("mock.scene", "your-scene")`
- 跳过 mock：`RpcContext.getContext().setAttachment("mock.skip", "true")`

### 5. 缓存管理与诊断

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/rpc/health` | 整体健康检查 |
| GET | `/rpc/service-health` | 服务级健康状态 |
| GET | `/rpc/cache-stats` | 缓存统计（总数、健康、不健康） |
| POST | `/rpc/clear-cache` | 清除全部缓存 |
| POST | `/rpc/clear-service-cache` | 清除指定服务缓存 |
| POST | `/rpc/clear-expired-cache` | 清除过期缓存 |
| GET | `/rpc/diagnose-method` | 方法签名诊断 |
| POST | `/rpc/validate-params` | 参数校验 |
| POST | `/rpc/recover-services` | 服务恢复 |

### 6. 限流

- 每秒最大请求数：100
- 最大并发数：1000
- 超出限制返回 `"Request too frequent"`

## 快速启动

### 环境要求

- JDK 1.8+
- MySQL 5.7+
- Nacos 2.x

### 数据库初始化

```sql
-- 执行建表脚本
source start/src/main/resources/sql/mock_rule.sql
```

### 配置

通过环境变量或修改 `application.yml`：

| 变量 | 说明 | 默认值 |
|------|------|--------|
| `SERVER_PORT` | HTTP 端口 | 8080 |
| `DUBBO_PORT` | Dubbo 协议端口 | 20891 |
| `DUBBO_REGISTRY_ADDRESS` | Nacos 注册中心 | nacos://127.0.0.1:8848 |
| `NACOS_NAMESPACE` | Nacos 命名空间 | public |
| `NACOS_USER` / `NACOS_PASS` | Nacos 认证 | nacos/nacos |
| `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_DB` | MySQL 连接 | 127.0.0.1:3306/vanguard_utility |
| `MYSQL_USER` / `MYSQL_PASS` | MySQL 认证 | root/root |
| `MOCK_RULE_URL` | 外部 Mock 服务回退地址 | http://localhost:8081 |

### 启动

```bash
mvn clean package -DskipTests
java -jar start/target/vanguard-utility-start.jar
```

## 请求/响应格式

所有端点统一使用 `ApiResponse` 包装：

```json
{
    "code": 200,
    "message": "success",
    "data": { ... }
}
```

失败时：

```json
{
    "code": 500,
    "message": "RPC invoke failed: No provider available",
    "data": null
}
```
