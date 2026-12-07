# 候车 2.3

候车是一款轻量的 Android 实时公交查询工具，用来补充百度地图、高德地图等常用地图软件的公交查询。它能查询部分在地图上显示不够准确的公交线路，提供站点顺序、车辆所在站段和预计到站时间。

- **安装包小**。候车 2.3 的 APK 约 82 KiB。
- **内存占用低**。采用原生 Android 界面，公交信息按需加载。

应用免费、无广告、无需登录。默认城市为福建南平，收藏和最近一次到站信息保存在本机。

## 安装

将 [安装包](dist/houche.apk) 传到 Android 6.0 或以上的手机，打开并按系统提示安装。同签名旧版可直接覆盖安装，城市设置和收藏会保留。

## 使用

- **查线路**：从首页搜索框进入「线路」，输入线路编号并选择方向。`k3` 和 `K3` 匹配相同线路。在线路详情点选上车站可看实时到站、剩余站数及距离。站序图把公交图标放在车辆所在的两站之间，高亮下一站。已进站的车辆在该站标为「已到站」。点「车辆位置」可查看车辆所在站段或进站状态。
- **查站点**：从首页搜索框进入「站点」，输入公交站名或其中几个字，打开结果即可查看该站的途经线路、各方向及到站预报。点任一方向进入线路详情。
- **附近站点**：先在首页确认城市，再点「附近站点」并允许前台定位。点任一站打开到站看板，同一线路的各方向会相邻显示，每条记录保留自己的终点和到站状态。如果位置偏差较大，可授权精确位置后重新定位。
- **收藏**：在线路详情选好站后点星标「收藏」。首页显示实时到站和查询时间。点卡片打开详情，长按卡片可以换站、取消收藏或选择小组件站点。
- **到站提醒**：在线路详情点「到站提醒」。若最近一班预计在 2 分钟内到站，或已确认车辆进站，应用会发通知。一次追踪一条线路的一个站，最长持续 45 分钟。可从详情页或常驻通知中结束提醒。Android 13 及更新版本需要开启通知权限。
- **桌面小组件**：点首页的「添加小组件」查看手动步骤，兼容的桌面还可点「系统添加」。手动添加时，长按桌面空白处或双指捏合，打开「组件」或「小组件」，找到「候车」并添加。默认展示第一条收藏，长按收藏可更换。桌面显示最近一次查询时间，点刷新图标即时查询，点正文打开线路。系统周期更新约每 30 分钟调度，实际间隔受桌面和系统省电策略影响。
- **切换城市**：点击首页右上角的城市。各城市、线路和时段的覆盖可能不同，部分车次只提供站数或车辆位置。
- **建阳区**：城市为南平时，可以直接搜索 `建阳`、`建阳1路` 或 `k3`。定位到建阳后，也可通过「附近站点」查看周边车站。

## 从源码构建

在 Windows 安装 JDK 17 或更新版本、Android SDK Platform 35、Build Tools 35.0.0。在项目目录运行：

```powershell
./build.ps1 -SdkRoot 'C:/path/to/Android/Sdk'
```

脚本编译、对齐并签名，输出 `dist/houche.apk`。使用本机 Android Debug 密钥。另一台机器重新构建时，覆盖安装要求使用相同签名。

## 验证查询

测试使用 Maven Central 的 `com.vaadin.external.google:android-json:0.0.20131108.vaadin1`。在项目目录运行：

```powershell
$jsonJar = 'C:/path/to/android-json.jar'
$src = 'app/src/main/java/com/commute/busboard'
javac -encoding UTF-8 -cp $jsonJar -d out "$src/TransitSource.java" "$src/Coordinates.java" `
    "$src/MyGolbs.java" "$src/Chelaile.java" "$src/VehicleTimeline.java" `
    tests/MyGolbsTest.java tests/TransitTest.java tests/LiveTransitTest.java
java -cp "out;$jsonJar" com.commute.busboard.MyGolbsTest
java -cp "out;$jsonJar" com.commute.busboard.TransitTest
java '-Dsun.net.http.allowRestrictedHeaders=true' '-Dstdout.encoding=UTF-8' -cp "out;$jsonJar" com.commute.busboard.LiveTransitTest
```

前两项验证解析、车辆站段和提醒阈值。最后一项实际查询南平两个数据源的站名、附近站点、双向到站看板、站序和实时接口，并核验建阳 K3 的大小写匹配和实时数据。夜间或停运时，真实响应可能只有运营状态。

详见 [设计说明](SPEC.md) 和 [验证记录](TASKS.md)。
