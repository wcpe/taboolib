# JVM ABI 文本快照 v1

本格式用于审查 TabooLib 实际发布构件的 JVM 链接接口。根工程应用 [`taboolib.abi`](src/main/java/taboolib/buildlogic/AbiPlugin.java) 插件。`check` 依赖 `checkBinaryApi`，也可单独执行后者。检查器与 ASM 作为独立的 JAR 资源随构建插件提供，在独立的 JDK 21 进程内运行。框架发布件与根项目测试均不依赖检查器。

插件通过 `buildVersions.previousRelease` 选择上一正式版，用 `.github/api/<版本>.sha256` 锁定正式版构件。默认从正式仓库解析，也可用 `-PapiBaselineRepo=<本地 Maven 仓库目录>` 指向已准备的镜像。候选来自各模块名为 `maven` 的发布配置，按发布坐标选取唯一无分类的 JAR，包含最终组装的 Provider。检查器校验正式版摘要、比对接口、核对 `.github/api/exceptions.tsv` 并运行旧消费者。报告位于 `build/reports/binary-api.md`。

[BinaryApiCheck](src/analyzer/java/taboolib/abi/BinaryApiCheck.java) 读取字节码、选择公开类型并解析继承关系。[AbiSnapshot](src/analyzer/java/taboolib/abi/AbiSnapshot.java) 从同一份 `Hierarchy` 截取一个构件的一个分区。`encode()` 返回规范字节，`decode(bytes)` 恢复只读模型。这里仅定义格式和读写行为。批量写文件、快照比对和历史归档将分别由 [#106](https://github.com/wcpe/taboolib/issues/106)、[#107](https://github.com/wcpe/taboolib/issues/107)、[#108](https://github.com/wcpe/taboolib/issues/108) 跟进。

## 文件结构

以下示例中，公开的 `Example` 通过非公开父类继承了方法 `read`。字段描述符保留了实际引用的重定位类型。各列之间使用一个制表符。

```text
abi	1	top.wcpe.taboolib	common	main
type	stable	taboolib/Example	PUBLIC	taboolib/internal/Base
base	taboolib/internal/Base
method	<init>	()V	PUBLIC
field	items	[Ltaboolib/library/Item;	PROTECTED
method	read	()I	PUBLIC	class	taboolib/internal/Base
end	1
```

| 记录 | 后续各列 | 约定 |
| --- | --- | --- |
| `abi` | 格式版本、Maven 分组、构件名、分区 | 必须是第一行。分组固定为 `top.wcpe.taboolib`。构件名使用发布的 artifactId。格式版本独立于发布版本。 |
| `type` | 稳定性、类型内部名、访问标志、直接父类内部名 | 稳定性为 `stable` 或 `experimental`。无直接父类时末列留空。其后记录归属该类型，直到下一条类型或文件结束。 |
| `interface` | 接口内部名 | 每个直接实现或扩展的接口一行。 |
| `base`、`unresolved` | 父类型的解析标识 | 记录直接和间接父类、接口。无法解析的父类型标作 `unresolved`。沿用检查器对 `java/lang/Object` 的处理，仅在直接父类列保留它。 |
| `field`、`method` | 成员名、JVM 描述符、访问标志 | 本类声明的成员共四列，构造器以 `method` 和 `<init>` 表示。 |
| 同上，继承成员 | 再追加声明方种类、声明方的解析标识 | 共六列，种类为 `class` 或 `interface`。只记录按检查器规则解析出的有效成员，不继承构造器和接口静态方法。 |
| `end` | 类型数量 | 必须是最后一行。没有公开入口时计数为零，仍有文件头和结束行。 |

## 接口范围与归属

- `main` 为构件主包。Provider 的嵌套 JAR 使用原平台标识，如 `BUKKIT`、`VELOCITY`。分区内的类型名、直接父类、接口和描述符保持 JVM 内部名称，不改写包名。解析标识仅为平台包内的定义加上平台前缀，例如 `BUKKIT/taboolib/Example`。
- 平台父类型先查本平台，再查主包，不借用其他平台或独立模块。普通模块优先本构件，再查同版唯一可确定的依赖。JDK 类型沿用检查器的解析规则。比较时应使用一致的构件集合和 JDK。
- 只导出 `taboolib/` 与 `top/wcpe/shared/taboolib/` 下公开或受保护、非合成的入口。沿用检查器对内部包、匿名类和重定位第三方库的排除规则。隐藏父类型自身不单独导出，但经公开类型暴露的继承成员、来源和签名仍需保留。
- 类型记录可见性以及静态、抽象、最终、接口、注解、枚举标志。成员记录可见性、静态、最终、合成标志，方法另外保留桥接、抽象和可变参数标志，字段另外保留枚举、易变和瞬态标志。保留公开的 Kotlin 默认参数入口。访问标志采用 JVM 标志名去掉 `ACC_` 前缀，按名称排序并以逗号连接。
- 实验接口单独标记。Kotlin 的源码可见性不取代 JVM 可见性。方法体、调试信息、泛型签名、常量值和注解实参不参与 v1 编码。快照不能单独证明源码、内联调用或运行时行为兼容；正式版 JAR 比对和旧消费者运行检查仍由 `checkBinaryApi` 执行。

## 确定性与失败处理

使用 UTF-8，无 BOM，每行末尾为 LF，包括结束行。对转义前的字符串按 Java `String.compareTo` 排序。类型按内部名排列；每个类型内先写直接接口，再写按解析标识合并排序的父链，最后按成员名和描述符排列成员。顺序不依赖 JAR 条目、常量池或成员声明次序。

反斜杠、ISO 控制字符、Java 空白字符和代理代码单元统一写成 `\u` 加四位小写十六进制数。补充字符按 UTF-16 的两个代理代码单元分别转义。普通中文保留原文。文件不写入构建时间、机器路径、仓库地址和环境身份。

读取时拒绝未知版本、未知记录、同一归属的重复定义、非规范顺序或转义、缺少结束标记、类型计数不符和无效 UTF-8。读取方不加载业务类，也不从本机重新推断缺失父类型。格式校验不能替代对历史归档的摘要校验。

在仓库根目录运行 `./gradlew -p build-logic :abi:check` 验证格式、检查器及离线 TestKit 场景。运行 `./gradlew checkBinaryApi` 比对实际发布构件。Windows 下使用 `.\gradlew.bat`。
