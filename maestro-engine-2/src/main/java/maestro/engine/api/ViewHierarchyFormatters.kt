package maestro.engine.api

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import maestro.TreeNode

/** The compact form of a view hierarchy: abbreviated keys, defaults left out, and a schema that explains both. */
object ViewHierarchyFormatters {

    /**
     * Compact JSON format with filtering and abbreviated keys
     */
    fun extractCompactJsonOutput(node: TreeNode, platform: String): String {
        val compactData = createCompactWithSchema(node, platform)
        return jacksonObjectMapper()
            .setSerializationInclusion(JsonInclude.Include.NON_NULL)
            .writeValueAsString(compactData)
    }
    
    private fun createCompactWithSchema(node: TreeNode, platform: String): Map<String, Any?> {
        val result = mutableMapOf<String, Any?>()
        
        // Add platform-specific schema
        result["ui_schema"] = createPlatformSchema(platform)
        
        // Convert the tree to compact structure using existing logic
        result["elements"] = compactTreeData(node, platform)
        
        return result
    }
    
    private fun createPlatformSchema(platform: String): Map<String, Any?> {
        return when (platform) {
            "android" -> createAndroidSchema()
            "ios" -> createIOSSchema()
            else -> createIOSSchema() // Default to iOS if unknown
        }
    }
    
    private fun createAndroidSchema(): Map<String, Any?> {
        return mapOf(
            "platform" to "android",
            "abbreviations" to mapOf(
                "b" to "bounds",
                "txt" to "text",
                "rid" to "resource-id",
                "a11y" to "content-desc",
                "hint" to "hintText",
                "cls" to "class",
                "scroll" to "scrollable",
                "c" to "children"
            ),
            "defaults" to mapOf(
                "enabled" to true,
                "clickable" to false,
                "focused" to false,
                "selected" to false,
                "checked" to false,
                "scrollable" to false,
                "txt" to "",
                "hint" to "",
                "rid" to "",
                "a11y" to "",
                "cls" to ""
            )
        )
    }
    
    private fun createIOSSchema(): Map<String, Any?> {
        return mapOf(
            "platform" to "ios",
            "abbreviations" to mapOf(
                "b" to "bounds",
                "txt" to "text",
                "rid" to "resource-id",
                "a11y" to "accessibilityText",
                "hint" to "hintText",
                "val" to "value",
                "c" to "children"
            ),
            "defaults" to mapOf(
                "enabled" to true,
                "focused" to false,
                "selected" to false,
                "checked" to false,
                "txt" to "",
                "hint" to "",
                "rid" to "",
                "val" to "",
                "a11y" to ""
            )
        )
    }
    
    /**
     * Recursively processes the UI tree to create a compact representation by:
     * 1. Filtering out meaningless nodes (zero-size, empty containers)
     * 2. Converting remaining nodes to abbreviated attribute maps
     * 3. Flattening the hierarchy by removing wrapper containers
     */
    private fun compactTreeData(node: TreeNode, platform: String): List<Map<String, Any?>> {
        // Skip zero-size elements (invisible/collapsed elements serve no automation purpose)
        if (hasZeroSize(node)) {
            return node.children.flatMap { compactTreeData(it, platform) }
        }
        
        // Skip nodes with no meaningful content (empty containers that only provide structure)
        if (!hasNonDefaultValues(node, platform)) {
            return node.children.flatMap { compactTreeData(it, platform) }
        }
        
        // Process this node - convert to compact representation with abbreviated attributes
        val element = convertToCompactNode(node).toMutableMap()
        
        // Recursively process children with same filtering rules
        val children = node.children.flatMap { compactTreeData(it, platform) }
        
        // Add children array only if there are meaningful child elements
        if (children.isNotEmpty()) {
            element["c"] = children
        }
        
        return listOf(element)
    }
    
    private fun hasZeroSize(node: TreeNode): Boolean {
        val bounds = node.attributes["bounds"] ?: return false
        val boundsPattern = Regex("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]")
        val matchResult = boundsPattern.find(bounds) ?: return false
        val (x1, y1, x2, y2) = matchResult.destructured
        val width = x2.toInt() - x1.toInt()
        val height = y2.toInt() - y1.toInt()
        return width == 0 || height == 0
    }
    
    private fun hasNonDefaultValues(node: TreeNode, platform: String): Boolean {
        // Check for non-default boolean states (TreeNode properties)
        if (node.clickable == true) return true
        if (node.checked == true) return true
        if (node.enabled == false) return true  // False is non-default
        if (node.focused == true) return true
        if (node.selected == true) return true
        
        // Get platform-specific defaults from schema
        val schema = createPlatformSchema(platform)
        @Suppress("UNCHECKED_CAST")
        val defaults = schema["defaults"] as Map<String, Any?>
        
        // Check all attributes against their defaults
        for ((attr, value) in node.attributes) {
            if (value.isNullOrBlank()) continue
            
            val defaultValue = defaults[attr]
            val isNonDefault = when (defaultValue) {
                is String -> value != defaultValue
                is Boolean -> value.toBooleanStrictOrNull() != defaultValue
                is Int -> value.toIntOrNull() != defaultValue
                else -> !value.isNullOrBlank() // For attributes not in defaults, non-blank means meaningful
            }
            if (isNonDefault) return true
        }
        
        return false
    }
    
    /**
     * Converts a TreeNode to a compact map representation by:
     * 1. Inlining attributes directly into the output (no nested "attributes" object)
     * 2. Using abbreviated keys (e.g., "b" for "bounds", "txt" for "text") 
     * 3. Including only non-default values to minimize output size
     * 4. Flattening the structure for easier LLM consumption
     */
    private fun convertToCompactNode(node: TreeNode): Map<String, Any?> {
        val result = mutableMapOf<String, Any?>()
        
        // Inline attributes with abbreviated keys (only if non-empty)
        val bounds = node.attributes["bounds"]
        if (!bounds.isNullOrBlank()) result["b"] = bounds
        
        val accessibilityText = node.attributes["accessibilityText"]
        if (!accessibilityText.isNullOrBlank()) result["a11y"] = accessibilityText
        
        val text = node.attributes["text"]
        if (!text.isNullOrBlank()) result["txt"] = text
        
        val value = node.attributes["value"]
        if (!value.isNullOrBlank()) result["val"] = value
        
        val resourceId = node.attributes["resource-id"]
        if (!resourceId.isNullOrBlank()) result["rid"] = resourceId
        
        val className = node.attributes["class"]
        if (!className.isNullOrBlank()) result["cls"] = className
        
        // For Android, also check content-desc (maps to a11y in schema)
        val contentDesc = node.attributes["content-desc"]
        if (!contentDesc.isNullOrBlank()) result["a11y"] = contentDesc
        
        val hintText = node.attributes["hintText"]
        if (!hintText.isNullOrBlank()) result["hint"] = hintText
        
        val scrollable = node.attributes["scrollable"]
        if (scrollable == "true") result["scroll"] = true
        
        // Inline TreeNode boolean properties (only if non-default)
        if (node.clickable == true) result["clickable"] = true
        if (node.checked == true) result["checked"] = true
        if (node.enabled == false) result["enabled"] = false  // false is non-default
        if (node.focused == true) result["focused"] = true
        if (node.selected == true) result["selected"] = true
        
        return result
    }
}