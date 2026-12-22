# 拼音输入法

安卓拼音输入法：中文九键、自造词、模糊拼音、英文在中文九键内录入。

- 快捷栏「翻译」键：中 / 英 / 日互译，谷歌 / MyMemory / 自有 AI API 三引擎自动回退
- AI 服务商预设：OpenAI、Kimi、千问、元宝（腾讯混元）、自定义，带测试连接
- AI Key 经 AndroidKeyStore 加密存储（StrongBox → TEE），锁屏不可解密

稳定版 1.0.158；最新交付 1.0.198（待真机实测），安装包见 [Releases](https://github.com/ATGTF/pinyin-ime/releases)。

词库 `dict.txt` 因单文件大小限制拆为 3 个分片，构建前按仓库内说明合并。
