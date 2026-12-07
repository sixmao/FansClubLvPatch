# FansClubLvPatch

抖音粉丝团等级显示替换模块（LSPosed / Xposed）

## 功能

- 粉丝团等级 **11 级 → 显示为 12 级**
- 其他等级原样不动
- 覆盖所有粉丝团场景：H5 页面、礼物面板、IM 消息、贡献榜、个人页

## 原理

基于 抖音 41.4.0（versionCode 410401）真实反编译结果：

```
FansClubData.getDataNode().LJII(FansClubData.meta_level, 0)  ← 读等级
       ↓
X.0Hon.LIZIZ(LX/08kV;)LX/0JIr;    ← 粉丝团数据 → UI 模型（唯一转换器）
       ↓
0JIr(团名, 等级, 状态, 徽章, 守护)
       ↓
页面上显示的 "11"
```

模块在 `X.0Hon.LIZIZ` 执行前，把 `FansClubData` 里的 `level` 从 11 改写成 12：

```java
Object node    = getDataNode();
Object meta    = FansClubData.meta_level;
int lv         = node.LJII(meta, 0);   // 读
if (lv == 11) node.LJIJ(meta, 12);     // 写
```

`LJIJ(meta, value)` 是 ModelX DataNode 的字段写入方法（反编译确认，instructionCount 233）。

## 编译

推送到 GitHub 后自动由 Actions 编译，产物在 Actions 页面的 Artifacts 里（`FansClubLvPatch-APK`）。

本地编译：

```bash
./gradlew assembleRelease
```

## 安装

1. 安装 APK
2. LSPosed 中启用模块，勾选「抖音」
3. 强停抖音后重新打开

## 验证

LSPosed 日志过滤 `FansClubLvPatch`，应能看到：

```
FansClubLvPatch: hooked X.0Hon.LIZIZ
FansClubLvPatch: patched level 11 -> 12
```

## 适配说明

抖音版本更新会改变混淆名。若失效，需要重新确认：

| 目标 | 当前值 | 查找方式 |
|---|---|---|
| 转换器类 | `X.0Hon` | MT 反编译搜 `FansClubData.meta_level` 的引用方 |
| 转换方法 | `LIZIZ` | 上述类里参数为 `08kV` 返回 `0JIr` 的静态方法 |
| level 元数据 | `meta_level` | `FansClubData.<clinit>` 里 `"level"` 对应的字段 |
| DataNode 写入 | `LJIJ` | `1GcT` 类中 `(07Uv, Object)V` 签名的方法 |
