package com.uconomy.data.model

/**
 * 数据层对外抛出的异常（设计书 3.3「参数不合法时直接抛异常，由调用方捕获并提示用户」）。
 *
 * 用密封类是为了让 UI 能 `when` 穷举处理，而不是靠字符串判断：
 * - [InvalidArgument]：入参不合法（金额 ≤ 0、时间 ≤ 0、备注超长、source/status 取值非法、
 *   pending 却带了分类、confirmed 却没带分类……）。
 * - [NotFound]：目标 id 不存在。
 * - [PresetLocked]：试图改名/删除预设分类。
 *
 * 注意：这些都是**可预期的业务异常**，不是程序缺陷，UI 应提示用户而不是上报崩溃。
 */
sealed class UconomyException(message: String) : Exception(message) {

    class InvalidArgument(message: String) : UconomyException(message)

    class NotFound(message: String) : UconomyException(message)

    class PresetLocked(message: String) : UconomyException(message)
}
