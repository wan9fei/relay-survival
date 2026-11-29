# libs/ —— 编译期依赖（compileOnly）

本目录的两个 jar **只用于编译**，不会被打进 `relay-survival-*.jar`，运行时也不需要它们：

| 文件 | 来源 | 许可证 | 说明 |
| --- | --- | --- | --- |
| `bingo-api-2.15.1.jar` | [Yet Another Minecraft BINGO](https://gitlab.com/horrificdev/bingo/)（作者 fennifith）官方 API 子模组，**未修改的上游构建产物** | LGPL-3.0-only（许可证全文见 [LICENSE-bingo-api-LGPL-3.0.txt](LICENSE-bingo-api-LGPL-3.0.txt)） | 供 `src/main/java/com/jhjack/relay/bingo/` 中的桥接代码编译使用；运行时由服务器上的 Bingo 模组提供 |
| `kotlin-stdlib-2.4.21.jar` | [Kotlin Standard Library](https://kotlinlang.org/)（JetBrains s.r.o.） | Apache-2.0（许可证全文见 [LICENSE-kotlin-stdlib-Apache-2.0.txt](LICENSE-kotlin-stdlib-Apache-2.0.txt)） | Bingo API 是 Kotlin 写的，编译期需要 Kotlin 标准库符号；运行时由服务器上的 `fabric-language-kotlin` 提供 |

## 为什么放在仓库里

`build.gradle` 用 `compileOnly files(...)` 引用它们，这样克隆仓库后**直接 `./gradlew build` 就能编译**，不需要手动找 jar。
若你只是使用本模组（而不是构建），**不需要**这两个文件。

## 许可提示

- 两个 jar 均为**未修改**的上游构建产物，仅作为仓库内的编译期副本分发；若你二次分发本仓库，请保留本 README、`NOTICE` 以及对应的许可证全文。
- `bingo-api` 以 LGPL-3.0 发布：对应源码可在 <https://gitlab.com/horrificdev/bingo/> 获取。
- 如上游作者要求移除，可删除对应 jar；此时需要自行提供该 API（见 [../docs/bingo模式.md](../docs/bingo模式.md)）。
