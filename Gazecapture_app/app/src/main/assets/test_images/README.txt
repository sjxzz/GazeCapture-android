请把用于一致性验证的图片放在此目录下（app/src/main/assets/test_images）。
- 格式：jpg 或 png。
- 要求：人脸尽量位于图片中心，以便当前的确定性裁剪（中心 50% 区域）能正确覆盖人脸。

示例使用流程：
1. 将若干测试图片添加到此目录（例如 test1.jpg, test2.jpg）。
2. 在设备上安装并打开应用，点击 "Verify Model" 按钮。
3. 应用会在内部存储创建 `device_consistency.csv`，路径示例：`/data/data/<package>/files/device_consistency.csv`。
4. 使用桌面脚本 `pytorch/device_consistency_reference.py` 生成参考 CSV，并比对两者输出。