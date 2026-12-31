# 起床战争王子豪

Fabric 客户端模组：按自定义按键或玩家死亡时，从文本集里随机发送一条聊天消息。支持在游戏内用 `/wangzihao` 指令热修改配置。

v1.2 新增：自身不死图腾、击杀敌人、攻击触发敌方不死图腾三种触发方式，以及带注释的 JSON 配置与更多变量。

## 安装

1. 安装对应 Minecraft 版本的 [Fabric Loader](https://fabricmc.net/) 和 Fabric API。
2. 从 [Releases](https://github.com/Senmo-awa/bedwar-princehao/releases) 下载与你游戏版本一致的 JAR，放入 `mods` 文件夹。
3. 启动游戏。

支持版本：`1.21.11`、`26.1`、`26.1.1`、`26.1.2`、`26.2`、`26.3`、`26.4`、`26.4.1`。

## 使用

- **按键**：默认未绑定。进入 **选项 → 控制 → 按键绑定**，找到分类 **起床战争王子豪**，为 **一键开豪** 设置按键。
- **死亡**：自己死亡时自动发送（默认开启）。
- **自身不死图腾**：自己触发不死图腾后发送死亡文本集（默认关闭）。
- **击杀敌人**：击杀最近 15 秒内攻击过的敌人后发送按键文本集（默认关闭）。
- **敌方不死图腾**：自己攻击导致敌人触发不死图腾后发送按键文本集（默认关闭）。

## 配置

首次启动会生成 `config/bedwar-princehao/config.json`。它是带注释的 JSON（JSONC）：支持 `//`、`/* */` 注释，也兼容标准 JSON；数组最后一个元素后不要加逗号。

- `textSets`：文本集。每个文本集是字符串数组，至少一条非空文本；触发时随机选一条。每条解析后不超过 256 字符，超长会跳过。
- `textSetMapping`：每种触发方式使用的文本集名称（必须是 `textSets` 里的键）。可以新增任意文本集并让一种或多种触发方式指向它。
- 以 `/` 开头的文本会作为命令发送，不添加前缀；其余作为普通聊天消息，遵循 `keyTextPrefix`（按键/击杀类）或 `deathTextPrefix`（死亡/自身图腾类）。
- `autoSendDeathText`、`autoTotemDeathText`、`autoKillKeyText`、`autoEnemyTotemKeyText` 分别是四种自动触发开关。

常用变量（`{}` 和 `%...%` 两种写法都由本模组本地替换）：

| 变量 | 含义 |
| --- | --- |
| `{自己的玩家名}` / `%player:name%` | 自己的游戏昵称 |
| `{被击杀者名字}` / `{目标名字}` | 击杀或敌方图腾触发时的目标昵称，其他触发为空 |
| `{时间}` / `%server:time%` | 本地时间 `HH:mm:ss` |
| `{日期}` | 本地日期 `yyyy-MM-dd` |
| `{血量}` / `%player:health%` | 自己当前生命值 |
| `{最大血量}` / `%player:max_health%` | 自己最大生命值 |
| `{X}` `{Y}` `{Z}` / `%player:pos_x%` 等 | 自己当前整数坐标 |
| `{世界名}` / `%world:name%` | 当前维度 ID |
| `{服务器名}` / `%server:name%` | 当前服务器地址，单人游戏显示“单人游戏” |
| `{触发方式}` | `key` / `death` / `selfTotem` / `kill` / `enemyTotem` |
| `%player:displayname%` | 自己带格式的显示名文本 |

`config.json` 内有完整注释说明和默认文本集。兼容的是常用 Placeholder API 占位符的本地替换，不包含其他服务端插件的自定义变量。

从 v1.1 升级时，如果 `config.json` 不存在，会自动导入旧版 `config.properties` 的设置与两份文本文件；旧文件之后不再使用。

## 游戏内指令

以下均为客户端指令，只修改本地配置：

| 指令 | 作用 |
| --- | --- |
| `/wangzihao` 或 `/wangzihao status` | 查看当前配置 |
| `/wangzihao reload` | 重新加载 `config.json` |
| `/wangzihao prefix <前缀>` | 修改并保存自定义前缀 |
| `/wangzihao keyprefix <true\|false>` | 开关按键文本前缀 |
| `/wangzihao deathprefix <true\|false>` | 开关死亡文本前缀 |
| `/wangzihao autodeath <true\|false>` | 开关死亡自动发送 |
| `/wangzihao autototem <true\|false>` | 开关自身不死图腾死亡文本 |
| `/wangzihao autokill <true\|false>` | 开关击杀敌人按键文本 |
| `/wangzihao autoenemytotem <true\|false>` | 开关敌方不死图腾按键文本 |

## 许可

本项目使用 [MIT License](LICENSE) 开源。
