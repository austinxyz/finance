package com.finance.app.service;

/**
 * 删除例外的可追溯上下文。
 *
 * <p>{@link ProtectedDataType} 让某些类型在受保护家庭下仍可删除。那是把一道防线
 * 开了口子，而开口子的配套控制就是这条痕迹：删的是哪个期间、几笔、谁删的。
 * 只记 familyId 和一句自由文本，等于放宽了权限却查不出任何东西。
 *
 * <p><b>operatorUserId 必须来自已认证主体</b>，不要在调用点手写。用
 * {@code AuthHelper.deleteTrace(authHeader, period, count)} 构造 —— 它从 JWT 取
 * 用户，调用点没有机会填一个好看的名字进去。直接 new 这个 record 的唯一正当场合
 * 是测试。
 *
 * <p>关于 {@code recordCount}：校验发生在删除<b>之前</b>，所以这里记的是
 * 「打算删几笔」而不是「实际删了几笔」。这个 seam 上拿不到后者 ——
 * 想要真正的事后核对，那是另一套机制（删除返回值与这里的声明比对），
 * 不属于本类的职责。字段名按它真实的含义读：intended count。
 *
 * <p>三个字段都是必填。缺字段时宁可拒绝删除，也不要在日志里留一行
 * {@code operator=null} —— 那种记录在需要追查时等于没有。
 */
public record DeleteTrace(String period, int recordCount, Long operatorUserId) {

    public DeleteTrace {
        if (period == null || period.isBlank()) {
            throw new IllegalArgumentException("删除例外必须记录期间");
        }
        if (operatorUserId == null) {
            throw new IllegalArgumentException(
                "删除例外必须记录操作者，且必须来自已认证主体 —— 用 AuthHelper.deleteTrace(...) 构造");
        }
        if (recordCount <= 0) {
            throw new IllegalArgumentException("删除例外必须记录笔数，且应大于 0");
        }
    }
}
