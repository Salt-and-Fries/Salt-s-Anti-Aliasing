package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.SceneBudget;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaBudget;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;

/** The local budget is advisory. VMA can also hold reusable suballocations. */
public record VulkanHeapBudget(long available, long largestHeap) {
    public static VulkanHeapBudget read(VkDevice device, long allocator) {
        try (var stack = MemoryStack.stackPush()) {
            var properties = VkPhysicalDeviceMemoryProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceMemoryProperties(device.getPhysicalDevice(), properties);
            var budgets = VmaBudget.calloc(VK12.VK_MAX_MEMORY_HEAPS, stack);
            Vma.vmaGetHeapBudgets(allocator, budgets);
            long available = 0;
            long largestHeap = 0;
            for (int i = 0; i < properties.memoryHeapCount(); i++) {
                var heap = properties.memoryHeaps(i);
                largestHeap = Math.max(largestHeap, heap.size());
                if ((heap.flags() & VK12.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) {
                    var budget = budgets.get(i);
                    available += Math.max(0L, budget.budget() - budget.usage());
                }
            }
            return new VulkanHeapBudget(available, largestHeap);
        }
    }

    public void warnIfTight(String label, SceneBudget request) {
        if (request.bytes() > available)
            SaltsAntiAliasing.LOGGER.warn("{} requests {} with {} MiB in the reported local memory budget",
                    label, request.describe(), available >> 20);
    }

    /** A single image larger than every heap cannot be allocated, even on a unified-memory GPU. */
    public boolean impossible(long imageBytes) { return largestHeap > 0 && imageBytes > largestHeap; }
}
