package com.example.kineto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareIntentKeyTest {

    @Test
    fun sameMimeTypeWithDifferentTextGetsDifferentKeys() {
        val first = ShareIntentKey.build(
            action = "android.intent.action.SEND",
            type = "text/plain",
            streamUris = emptyList(),
            clipUris = emptyList(),
            extraText = "first share",
            clipText = ""
        )
        val second = ShareIntentKey.build(
            action = "android.intent.action.SEND",
            type = "text/plain",
            streamUris = emptyList(),
            clipUris = emptyList(),
            extraText = "second share",
            clipText = ""
        )
        assertNotEquals(first, second)
    }

    @Test
    fun streamAndClipUrisBothChangeTheKey() {
        val stream = ShareIntentKey.build(
            action = "android.intent.action.SEND",
            type = "image/*",
            streamUris = listOf("content://media/external/images/media/1"),
            clipUris = emptyList(),
            extraText = "",
            clipText = ""
        )
        val withClip = ShareIntentKey.build(
            action = "android.intent.action.SEND",
            type = "image/*",
            streamUris = listOf("content://media/external/images/media/1"),
            clipUris = listOf("content://media/external/images/media/2"),
            extraText = "",
            clipText = ""
        )
        assertNotEquals(stream, withClip)
    }

    @Test
    fun uriSchemeCaseIsNormalizedAndDuplicateStreamAndClipCollapse() {
        val upper = ShareIntentKey.build(
            action = "android.intent.action.SEND",
            type = "image/*",
            streamUris = listOf("CONTENT://media/external/images/media/7"),
            clipUris = listOf("content://media/external/images/media/7"),
            extraText = "",
            clipText = ""
        )
        val lower = ShareIntentKey.build(
            action = "android.intent.action.SEND",
            type = "image/*",
            streamUris = listOf("content://media/external/images/media/7"),
            clipUris = emptyList(),
            extraText = "",
            clipText = ""
        )
        assertEquals(lower, upper)
    }

    @Test
    fun widgetAndUnsupportedActionsAreHandled() {
        assertEquals(
            "com.example.kineto.action.WIDGET_TAP_SHARE",
            ShareIntentKey.build(
                action = "com.example.kineto.action.WIDGET_TAP_SHARE",
                type = null,
                streamUris = emptyList(),
                clipUris = emptyList(),
                extraText = "",
                clipText = ""
            )
        )
        assertNull(
            ShareIntentKey.build(
                action = "android.intent.action.VIEW",
                type = "text/plain",
                streamUris = emptyList(),
                clipUris = emptyList(),
                extraText = "",
                clipText = ""
            )
        )
        assertNull(
            ShareIntentKey.build(
                action = null,
                type = null,
                streamUris = emptyList(),
                clipUris = emptyList(),
                extraText = "",
                clipText = ""
            )
        )
    }
}
