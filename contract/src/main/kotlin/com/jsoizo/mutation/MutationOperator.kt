package com.jsoizo.mutation

/** The rules that create mutations. `docs/mutations.md` describes each one under its [id]. */
enum class MutationOperator {
    /** `a < b` becomes `a <= b`. */
    BOUNDARY,

    /** The condition of an `if` or a `when` branch becomes `false` or `true`. */
    CONDITION,

    /** `a && b` and `a || b` become `a` or `b`. */
    LOGICAL_OPERAND,

    /** `a == b` becomes `a != b`, and `!a` becomes `a`. */
    NEGATION,

    /** `a ?: b` becomes `b`. */
    ELVIS,

    /** `a?.b` becomes `null`. */
    SAFE_CALL,

    /** `a as? T` becomes `null`. */
    SAFE_CAST,

    /** A call whose value is unused, such as `list.add(1)`, is skipped. */
    CALL_REMOVAL,

    /** `true` becomes `false`. */
    BOOLEAN_LITERAL,

    /** `a + b` becomes `a - b`. */
    ARITHMETIC,

    /** `a++` becomes `a--`, and `a += b` becomes `a -= b`. */
    INCREMENT,

    /** `a..b` becomes `a..<b`. */
    RANGE,

    /** `break` becomes `continue`. */
    LOOP_JUMP,

    /** `user.copy(name = n)` becomes `user.copy()`. */
    COPY_ARGUMENT;

    /** The name in the reports and in `docs/mutations.md`. */
    val id: String get() = name.lowercase().replace('_', '-')
}
