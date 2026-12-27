# 02 · LX 公共目录

本阶段接入 LX wy。按 LX Music Desktop 的 musicSearch、songList、leaderboard、singer 和 lyric 的字段与分页方式实现 Kotlin 适配，借用宿主现有匿名请求传输和歌词解析。没有加载远程 JS，也没有把 musicUrl 当作搜索接口。代码位于 overlay，调用点在 patches/02-lx-catalog.patch。

- 歌曲、歌单、专辑、歌手搜索共用 cloudsearch，兼容 result 与 LX 的 data.resources[].baseInfo.simpleSongData 两种响应。旧版 song/list/page 在上游标记为已停用。跨页 offset 按 (page-1)*limit 计算。
- explorePlaylists 接入分类、推荐、精品、排行榜，匿名歌单详情按 LX v3 请求，复用宿主对歌曲 ID 顺序、补页的处理。已登录的详情仍走带会话的库接口以保留私人歌单。专辑取 songs，歌手页面当前取首批 100 首。歌词交给原有逐字、译文和罗马音解析。
- 公共目录与 Provider 歌词不传账号 Cookie。原版直接调用登录客户端的歌词路径保留站内会话，空结果、占位或失败后尝试匿名公开歌词。原首页的个性化推荐、账号相关读取、非 wy 的歌单、榜单、专辑、歌手目录仍有原版入口。未接入的入口保持上游行为。未完成全部平台切换。
- LxWyCatalogTest 注入 JSON 响应检查协议和错误分支。测试数据不能证明在线可用。实际接口可用性需联网设备验证。

## 多平台歌曲搜索

LxSongSearch 对照 LX Mobile 的 kw、kg、tx/musicSearch.js 分别实现页码、分组、总数和请求封装，复用弥乐同平台的曲目映射。QQ 采用未登录的 musicu 请求，酷我只走 HTTPS，酷狗保留 hash 与 albumAudioId。在线结果、地区可用性和关停的接口需要实测。酷狗概念版和咪咕未接入这三个搜索适配器。
