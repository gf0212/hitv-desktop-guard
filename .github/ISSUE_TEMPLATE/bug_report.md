---
name: 问题反馈
about: 开机不进桌面、按 HOME 跳原厂、卡死、语音喊不出来
title: ''
labels: bug
assignees: ''
---

**现象**
（描述发生了什么，例如：按 HOME 后先跳原厂桌面再回三方桌面）

**设备与版本**
- 盒子型号 / 固件版本：
- 本 App 版本（界面底部或 `dumpsys package com.doubao.rescue | grep versionName`）：
- 目标桌面（包名 + 版本）：

**诊断信息**
```
adb shell "dumpsys window windows | grep -m1 mCurrentFocus"
adb shell "dumpsys accessibility | grep -c label=守护"
adb logcat -d -v time -s DoubaoGuard:*
```

**复现步骤**
1.
2.
