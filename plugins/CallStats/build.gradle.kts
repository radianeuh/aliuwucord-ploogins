version = "1.0.0"
description = "Shows call statistics for DMs and group DMs"

android {
    namespace = "com.aliuwucord.callstats"
}

aliucord {
    changelog.set(
        """
        # 1.0.0
        * Initial release
        """.trimIndent(),
    )

    deploy.set(false)
}
