# 轻小说下载器 · Wenku8 Downloader

一个原生 Android（Java）轻小说下载工具：在应用内登录 [wenku8](https://www.wenku8.net)，搜索书籍、按卷/按章勾选，下载成 **TXT** 或 **EPUB** 保存到手机本地目录。

> 纯本地运行，没有服务端、没有账号数据库。登录态来自站点的 Cookie，只保存在你自己的手机上。

<p align="center">
  <img src="docs/screenshot.png" width="720" alt="界面预览：搜索列表与下载记录">
</p>

---

## 功能

- **搜索**：书名 / 作者 / 编号三种模式，结果列表直接显示封面、作者、连载状态。
- **目录**：按卷折叠展示，支持整卷勾选、全书全选。
- **下载**：前台服务逐章抓取，通知栏显示进度，退出应用也会继续。
- **失败可见**：记录卡片直接标出「失败 3 章：第三十六章 魔王来袭、第三十七章 决战（timeout）」，不用点进去猜。
- **失败重试**：只补失败的章节，已下好的不重下；TXT 追加写回原文件，EPUB 用本地缓存重新打包。
- **两种格式**：TXT（合并成一本，或每章一个文件）/ EPUB 3（带目录、封面、分页，可导入多看、Apple Books、KOReader）。
- **插图**：EPUB 会下载章节插图并按原文位置嵌入；TXT 是纯文本，导出时把 `[插图]` 占位整行删掉，不会留下一堆空标记。
- **保存位置**：通过 SAF 选择任意目录，外置存储卡、网盘同步目录都可以。
- **下载记录**：进度、失败清单、文件位置、断点续下，重启不丢。
- **登录不掉线**：登录页自动把 Cookie 有效期设为一年，再把 Cookie 补上长期有效期落盘；重启、清后台、隔几天打开都不用重新登录。

## 界面

| 发现 | 记录 | 书籍详情 |
|---|---|---|
| 搜索 + 封面列表 + 线路状态 | 失败章节与一键重试 | 卷章勾选、下载格式 |

整体是纸感米白配色，衬线标题 + 深墨色按钮，没用 Material 默认样式，避免"随便糊的 Demo"感。

---

## 安装

到 [Releases](../../releases) 下载最新的 `*.apk` 直接安装（Android 5.0+，约 160 KB）。

首次打开需要点右上角「登录」，在应用内网页里输入账号、密码和 4 位验证码，登录成功后点「完成」。

> 从旧版本升级的话，需要重新登录一次：旧版存下的是 session cookie，本身已经失效。重新登录后有效期是一年，之后不会再隔几天掉一次。

## 构建

环境：

- JDK 17
- Android SDK Platform 34 + Build Tools 34
- Gradle 由 wrapper 提供（8.7），首次构建需要联网下载依赖

```bash
git clone https://github.com/QIMIYI/wenku8-downloader.git
cd Wenku8Downloader
# 在根目录新建 local.properties，写入你的 SDK 路径
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

./gradlew assembleDebug        # 调试包
./gradlew testReleaseUnitTest  # 单元测试（31 项）
```

要打正式签名的 release 包，在根目录放一个 `keystore.properties`（**不要提交到仓库**）：

```properties
storeFile=keystore/release.jks
storePassword=你的密码
keyAlias=你的别名
keyPassword=你的密码
```

生成密钥：

```bash
keytool -genkeypair -v -keystore keystore/release.jks -alias wenku8 \
        -keyalg RSA -keysize 2048 -validity 10000
```

没有 `keystore.properties` 时，`assembleRelease` 会产出未签名的 APK，不影响编译和测试。

---

## 技术要点

这个项目有意思的地方不在 UI，而在于怎么稳定地把一个对爬虫不友好的站点抓下来。

### 1. 浏览器内核优先，直连降级

站点对 `HttpURLConnection` 这类客户端会返回一个 42 字节的 `Welcome` 占位页（Cloudflare 类前置防护），换域名、换 UA 都没用。所以抓取主通道是**应用内的 WebView**：与手机 Chrome 走同一套网络栈，天然带完整 TLS 指纹和 Cookie。

`util/Browser.java` 维护一个隐藏 WebView，页面加载完再在同源上下文里用 XHR 取内容，通过 `JavascriptInterface` 把结果回传给 Java。直连（`util/Http.java`）只作为降级通道，并会记住 10 分钟内失败的线路，避免每次都重试坏线路。

### 2. GBK 乱码

站点是 GBK 编码，XHR 默认按 UTF-8 解码会全是乱码。处理方式是 `xhr.overrideMimeType('text/plain; charset=gbk')`，拿到的 `responseText` 已经是正确的中文；直连通道则用 `InputStreamReader("GBK")`。

### 3. 搜索有 5 秒冷却

两次搜索间隔小于 5 秒，站点返回「搜索间隔时间不得少于 5 秒」的错误页，而不是空结果——旧版本就是把这个错误页当成"没搜到"。现在脚本会识别 `TOO_FAST` 标记，客户端节流 6.3 秒并最多自动重试 3 次。

### 4. 搜索结果是一堆重复链接

结果页是 `table.grid` 里的卡片流，每本书有 3 个相同 `href` 的链接（封面、标题、"我要阅读"），只有标题链接带 `tiptitle` 属性。提取脚本按书籍 ID 聚合，标题取 `tiptitle`，封面优先取卡片内 `img`（兼容 `data-src` 懒加载），取不到再按 ID 推导 `img.wenku8.com/image/{id/1000}/{id}/{id}s.jpg`。

### 5. 登录态为什么会自己掉

站点登录页有个「有效期」下拉，默认是「浏览器进程」，也就是 **session cookie**：进程一结束就失效。WebView 默认也不把 session cookie 写盘，所以表现成「过一阵又要登录」。

处理分三层：

1. 登录页自动把下拉改成「保存一年」（只在下拉还是默认值「浏览器进程」时改，用户自己选过就不动）；
2. 拿到 Cookie 后补上 `Max-Age=31536000` 和远期 `Expires` 再写回 `CookieManager`，强制它落盘；
3. 启动时把本地保存的 Cookie 写回各个镜像域（只补还没有 Cookie 的域，不覆盖更新的值）；每次离开界面、搜索成功、页面加载完都做一次快照。

另外 `Http` 会把响应里的 `Set-Cookie` 合并回本地，否则服务端刷新过 Cookie 后本地还是旧值。

### 6. 插图只进 EPUB

正文抓取时 `div.divimage` 和零散 `<img>` 换成 `[插图]` 占位，同时按同样顺序收集图片地址。EPUB 打包时第 N 个占位填第 N 张图；TXT 导出前用 `Html.stripIllustrationMarks()` 把占位行整行删掉——纯文本放不进图片，但也不该留一堆 `[插图]`。

### 7. EPUB 是手写的

不引第三方库，`util/EpubWriter.java` 直接写 zip：`mimetype` 必须是第一个条目且**不压缩**，然后是 `META-INF/container.xml`、`OEBPS/content.opf`、`toc.ncx`、`nav.xhtml` 和每章一个 XHTML。正文做 XML 转义，避免章节里出现 `<` `&` 把阅读器搞崩。

### 8. 记录卡片要能说清"哪一章挂了"

`model/DownloadRecord` 除了进度，还保存失败章节的**标题、原始序号、失败原因**。重试时只把这些章节重新入队，`doneBase` 从已成功数继续，进度条不会倒退。TXT 合并模式用 `ContentResolver.openOutputStream(uri, "wa")` 真追加；网盘不支持时另存 `书名_补章.txt`，绝不覆盖原文件。

---

## 项目结构

```
Wenku8Downloader/
├── app/src/main/java/com/wenku8/reader/
│   ├── net/Wenku8Client.java        # 站点解析、封面地址推导、搜索结果解析
│   ├── util/Browser.java            # 隐藏 WebView 抓页面（同源 XHR + GBK 解码）
│   ├── util/Http.java               # 直连客户端（Cookie / GBK / gzip / 跳转）
│   ├── util/ImageLoader.java        # 封面加载（线程池 + 内存缓存 + 复用防错位）
│   ├── util/EpubWriter.java         # EPUB 3 打包
│   ├── ui/MainActivity.java         # 搜索、记录、设置
│   ├── ui/WebSearch.java            # 搜索页渲染、结果与封面提取、节流重试
│   ├── ui/BookActivity.java         # 目录、选章、发起下载
│   ├── ui/RecordAdapter.java        # 记录卡片（失败章节行 + 重试按钮）
│   ├── model/DownloadRecord.java    # 记录（含失败章节与原因）
│   ├── model/DownloadTask.java      # 任务模型（TXT/EPUB、重试、追加）
│   └── dl/DownloadService.java      # 前台服务：逐章下载 / 打包 EPUB
├── app/src/test/java/com/wenku8/reader/
│   ├── SmokeTest.java               # 四个页面的启动冒烟（Robolectric）
│   ├── FeatureTest.java             # 封面规则 / 失败记录 / 记录卡片
│   └── EpubTest.java                # EPUB 结构 / 任务模型 / 重试语义
└── docs/screenshot.png
```

## 测试

```bash
./gradlew testReleaseUnitTest
```

31 项单元测试覆盖：登录态快照/恢复/刷新/退出清理，封面地址推导、搜索结果聚合、失败章节序列化、重试任务只含失败章节、TXT 追加 vs EPUB 重打包、EPUB 的 mimetype/opf/ncx/nav/封面结构、插图占位与图片顺序一致、缺图跳过、TXT 导出删占位、正文 XML 转义、记录卡片在有/无失败时的显示。

EPUB 产物另外用 `ebooklib` 实际解析过：目录项、spine 顺序、封面元数据都对。

---

## 已知限制

- 站点偶尔会升级防护，抓取逻辑可能需要跟着调整。失败时应用会列出每条线路的具体状态，方便定位。
- 部分运营商对图片域名做劫持，封面会自动在 https / http、带 / 不带 Referer 之间重试，仍失败则退回首字占位，不影响下载。
- 插图只进 EPUB；TXT 导出时会删掉占位行。
- 只支持简体中文界面。

## 免责声明

本项目仅用于**个人学习 Android 开发与网络请求处理**。

- 代码不包含、不分发任何小说正文；所有内容由使用者自行从站点获取并保存在本地设备。
- 作品版权归原作者与出版方所有，请勿将下载内容用于传播、售卖或其他商业用途。
- 请遵守所在地区法律法规及目标站点的服务条款。因使用本工具产生的一切后果由使用者自行承担。

如果权利人认为本项目不妥，请提 Issue，我会配合处理。

## License

[MIT](LICENSE) © 2026
