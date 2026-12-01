package io.nisfeb.talon.urbit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class HeadsAsPostsTest {
    private fun parse(s: String) = Json.parseToJsonElement(s).jsonObject

    // groups-ui's /heads lists; init-posts' maps, each chat its one post.
    @Test fun `heads go in as init-posts, a chat with nothing in it left out`() {
        val heads = parse(
            """{"channels":[{"nest":"chat/~bus/general","recency":2,"latest":{"seal":{"id":"7"}}},
                            {"nest":"chat/~bus/empty","recency":1,"latest":null},
                            {"recency":1,"latest":{"seal":{"id":"8"}}},
                            "not a head"],
                "dms":[{"whom":"~nec","recency":3,"latest":{"seal":{"id":"~nec/9"}}},
                       {"whom":"0v4.club","recency":1,"latest":null}]}""",
        )
        assertEquals(
            parse(
                """{"channels":{"chat/~bus/general":{"latest":{"seal":{"id":"7"}}}},
                    "chat":{"~nec":{"latest":{"seal":{"id":"~nec/9"}}}}}""",
            ),
            headsAsPosts(heads),
        )
    }

    @Test fun `a ship that says nothing gives nothing`() {
        assertEquals(parse("""{"channels":{},"chat":{}}"""), headsAsPosts(parse("{}")))
    }
}
