/*
 *
 *  Copyright (c) 2022 mobile.dev inc.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 *
 */

package maestro

import kotlinx.coroutines.runBlocking
import maestro.UiElement.Companion.toUiElement
import maestro.UiElement.Companion.toUiElementOrNull
import kotlin.math.abs

typealias ElementFilter = (List<TreeNode>) -> List<TreeNode>

typealias ElementLookupPredicate = (TreeNode) -> Boolean

object Filters {

    val INDEX_COMPARATOR: Comparator<TreeNode> = compareBy(
        { it.toUiElementOrNull()?.bounds?.y ?: Int.MAX_VALUE },
        { it.toUiElementOrNull()?.bounds?.x ?: Int.MAX_VALUE },
    )

    fun intersect(filters: List<ElementFilter>): ElementFilter = { nodes ->
        filters
            .map { it(nodes).toSet() }
            .reduceOrNull { a, b -> a.intersect(b) }
            ?.toList() ?: nodes
    }

    fun compose(first: ElementFilter, second: ElementFilter): ElementFilter = compose(listOf(first, second))

    fun compose(filters: List<ElementFilter>): ElementFilter = { nodes ->
        filters
            .fold(nodes) { acc, filter ->
                filter(acc)
            }
    }

    fun ElementLookupPredicate.asFilter(): ElementFilter = { nodes ->
        nodes.filter { this(it) }
    }

    fun textMatches(regex: Regex): ElementFilter {
        return { nodes ->
            val textMatches = nodes.filter {
                it.attributes["text"]?.let { value ->
                    val strippedValue = value.replace('\n', ' ')

                    regex.matches(value)
                            || regex.pattern == value
                            || regex.matches(strippedValue)
                            || regex.pattern == strippedValue
                } ?: false
            }.toSet()

            val hintTextMatches = nodes.filter {
                it.attributes["hintText"]?.let { value ->
                    val strippedValue = value.replace('\n', ' ')

                    regex.matches(value)
                            || regex.pattern == value
                            || regex.matches(strippedValue)
                            || regex.pattern == strippedValue
                } ?: false
            }

            val accessibilityTextMatches = nodes.filter {
                it.attributes["accessibilityText"]?.let { value ->
                    val strippedValue = value.replace('\n', ' ')

                    regex.matches(value)
                            || regex.pattern == value
                            || regex.matches(strippedValue)
                            || regex.pattern == strippedValue
                } ?: false
            }.toSet()

            val supplementalDescriptionMatches = nodes.filter {
                // Only when the node has no other name: a supplemental description is documented
                // as purely supplemental, but on WebView 150+ an input's name arrives only here.
                if (!it.attributes["text"].isNullOrEmpty()
                    || !it.attributes["hintText"].isNullOrEmpty()
                    || !it.attributes["accessibilityText"].isNullOrEmpty()
                ) return@filter false

                it.attributes["supplementalDescription"]?.let { value ->
                    val strippedValue = value.replace('\n', ' ')

                    regex.matches(value)
                            || regex.pattern == value
                            || regex.matches(strippedValue)
                            || regex.pattern == strippedValue
                } ?: false
            }.toSet()

            // Android (only) surfaces AccessibilityNodeInfo.getError() as the `error` attribute. It carries user-visible text.
            val errorMatches = nodes.filter {
                it.attributes["error"]?.let { value ->
                    val strippedValue = value.replace('\n', ' ')

                    value.isNotEmpty() // 'error' is written for every node, often empty
                            && (regex.matches(value)
                            || regex.pattern == value
                            || regex.matches(strippedValue)
                            || regex.pattern == strippedValue)
                } ?: false
            }

            textMatches.union(hintTextMatches).union(accessibilityTextMatches).union(supplementalDescriptionMatches).union(errorMatches).toList()
        }
    }

    fun idMatches(regex: Regex): ElementFilter {
        return { nodes ->
            val exactMatches = nodes
                .filter {
                    it.attributes["resource-id"]?.let { value ->
                        regex.matches(value)
                    } ?: false
                }
                .toSet()

            val idWithoutPrefixMatches = nodes
                .filter {
                    it.attributes["resource-id"]?.let { value ->
                        regex.matches(value.substringAfterLast('/'))
                    } ?: false
                }
                .toSet()

            exactMatches
                .union(idWithoutPrefixMatches)
                .toList()
        }
    }

    fun sizeMatches(
        width: Int? = null,
        height: Int? = null,
        tolerance: Int? = null,
    ): ElementLookupPredicate {
        fun predicate(it: TreeNode): Boolean {
            if (it.attributes["bounds"] == null) {
                return false
            }

            val uiElement = it.toUiElement()

            val finalTolerance = tolerance ?: 0
            if (width != null) {
                if (abs(uiElement.bounds.width - width) > finalTolerance) {
                    return false
                }
            }

            if (height != null) {
                if (abs(uiElement.bounds.height - height) > finalTolerance) {
                    return false
                }
            }

            return true
        }

        return { predicate(it) }
    }

    fun below(otherFilter: ElementFilter): ElementFilter {
        return relativeTo(otherFilter) { it, other -> it.bounds.y > other.bounds.y }
    }

    fun above(otherFilter: ElementFilter): ElementFilter {
        return relativeTo(otherFilter) { it, other -> it.bounds.y < other.bounds.y }
    }

    fun leftOf(otherFilter: ElementFilter): ElementFilter {
        return relativeTo(otherFilter) { it, other -> it.bounds.x < other.bounds.x }
    }

    fun rightOf(otherFilter: ElementFilter): ElementFilter {
        return relativeTo(otherFilter) { it, other -> it.bounds.x > other.bounds.x }
    }

    fun relativeTo(otherFilter: ElementFilter, predicate: (UiElement, UiElement) -> Boolean): ElementFilter {
        return { nodes ->
            val matchingOthers = otherFilter(nodes)
                .mapNotNull { it.toUiElementOrNull() }

            nodes
                .mapNotNull { it.toUiElementOrNull() }
                .flatMap {
                    matchingOthers
                        .filter { other -> predicate(it, other) }
                        .map { other -> it to it.distanceTo(other) }
                }
                .sortedBy { (_, distance) -> distance }
                .map { (element, _) -> element.treeNode }
        }
    }

    fun containsChild(childFilter: ElementFilter): ElementFilter {
        return { nodes ->
            val matchingChildren = childFilter(nodes).toSet()
            nodes.filter { node ->
                node.children.any { child -> matchingChildren.contains(child) }
            }
        }
    }

    fun containsDescendants(filters: List<ElementFilter>): ElementFilter {
        fun ElementFilter.matches(node: TreeNode): Boolean {
            return invoke(listOf(node)).isNotEmpty() || node.children.any { matches(it) }
        }
        return { nodes ->
            nodes.filter { node ->
                filters.all { filter ->
                    node.children.any { filter.matches(it) }
                }
            }
        }
    }

    fun hasText(): ElementLookupPredicate {
        return {
            it.attributes["text"] != null
        }
    }

    fun isSquare(): ElementLookupPredicate {
        return {
            it.toUiElementOrNull()
                ?.let { element ->
                    abs(1.0f - (element.bounds.width / element.bounds.height.toFloat())) < 0.03f
                } ?: false
        }
    }

    fun hasLongText(): ElementLookupPredicate {
        return {
            (it.attributes["text"]?.length ?: 0) > 200
        }
    }

    fun index(idx: Int): ElementFilter {
        return { nodes ->
            val sortedNodes = nodes.sortedWith(INDEX_COMPARATOR)
            val resolvedIndex = if (idx >= 0) idx else sortedNodes.size + idx

            if (resolvedIndex < 0) {
                emptyList()
            } else {
                listOfNotNull(sortedNodes.getOrNull(resolvedIndex))
            }
        }
    }

    fun clickableFirst(): ElementFilter {
        return { nodes ->
            nodes.sortedByDescending { it.clickable }
        }
    }

    fun enabled(expected: Boolean): ElementFilter {
        return { nodes ->
            nodes.filter { it.enabled == expected }
        }
    }

    fun selected(expected: Boolean): ElementFilter {
        return { nodes ->
            nodes.filter { it.selected == expected }
        }
    }

    fun checked(expected: Boolean): ElementFilter {
        return { nodes ->
            nodes.filter { it.checked == expected }
        }
    }

    fun focused(expected: Boolean): ElementFilter {
        return { nodes ->
            nodes.filter { it.focused == expected }
        }
    }

    fun deepestMatchingElement(filter: ElementFilter): ElementFilter {
        return { nodes ->
            nodes.flatMap { node ->
                val matchingChildren = deepestMatchingElement(filter)(node.children)
                if (matchingChildren.isNotEmpty()) {
                    matchingChildren
                } else if (filter(listOf(node)).isNotEmpty()) {
                    listOf(node)
                } else {
                    emptyList()
                }
            }.distinct()
        }
    }

    /** Asks the browser on every call. Prefer the [OnDeviceQueries] overload. */
    fun css(maestro: Maestro, cssSelector: String): ElementFilter {
        return css(OnDeviceQueries(maestro), cssSelector)
    }

    fun css(queries: OnDeviceQueries, cssSelector: String): ElementFilter {
        return { nodes ->
            val matchingKeys = queries.matchKeys(OnDeviceElementQuery.Css(css = cssSelector))
            nodes.filter { node ->
                node.copy(children = emptyList()) in matchingKeys
            }
        }
    }

    /**
     * Asks the device each on-device query (CSS selector) once per [evaluating] block.
     *
     * [deepestMatchingElement] and [containsDescendants] call their filter once per node, and
     * each call would otherwise be a round trip to the device. Answers are dropped when the
     * block returns, so the next poll sees a fresh page. Not thread-safe.
     */
    class OnDeviceQueries(private val maestro: Maestro) {

        private var answers: MutableMap<OnDeviceElementQuery, Set<TreeNode>>? = null

        fun <T> evaluating(block: () -> T): T {
            if (answers != null) return block() // Nested call: keep the outer answers.

            answers = mutableMapOf()
            try {
                return block()
            } finally {
                answers = null
            }
        }

        /**
         * The matched elements, each without its children. The on-device query returns only
         * the matched element, while nodes from the hierarchy carry their descendants, and
         * TreeNode equality includes `children`. `bounds` keeps a childless node unique.
         */
        fun matchKeys(query: OnDeviceElementQuery): Set<TreeNode> {
            return answers?.getOrPut(query) { ask(query) } ?: ask(query)
        }

        private fun ask(query: OnDeviceElementQuery): Set<TreeNode> {
            val elements = runBlocking {
                maestro.findElementsByOnDeviceQuery(
                    timeoutMs = ON_DEVICE_QUERY_TIMEOUT_MS,
                    query = query,
                )
            }?.elements ?: emptyList()
            return elements.mapTo(HashSet()) { it.treeNode.copy(children = emptyList()) }
        }

        private companion object {
            const val ON_DEVICE_QUERY_TIMEOUT_MS = 5000L
        }
    }

}
