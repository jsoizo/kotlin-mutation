package com.jsoizo.mutation.contract

const val COMPILER_PLUGIN_ID = "com.jsoizo.kotlin-mutation"

/** The options of the compiler plugin. The Gradle plugin passes all of them except [OPERATOR], which the compiler tests use. */
enum class CompilerOption(
    val optionName: String,
    val valueDescription: String,
    val description: String,
    val required: Boolean = false,
    val repeatable: Boolean = false,
) {
    MANIFEST("manifest", "<absolute path>", "Output path for the mutation manifest", required = true),
    SOURCE_ROOT("sourceRoot", "<absolute path>", "Project directory used to compute relative source paths", required = true),
    BUILD_ROOT("buildRoot", "<absolute path>", "Build directory, whose generated sources get no mutations", required = true),
    OPERATOR("operator", "<id>", "Mutation operator to use instead of the default ones", repeatable = true),
    EXCLUDED_OPERATOR("excludedOperator", "<id>", "Mutation operator to leave out", repeatable = true),
    EXCLUDED_CALL("excludedCall", "<pattern>", "Qualified name of functions whose calls are not removed", repeatable = true);

    fun arguments(value: String): List<String> = listOf("-P", "plugin:$COMPILER_PLUGIN_ID:$optionName=$value")
}
