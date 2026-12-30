package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import java.util.HashMap;
import java.util.Map;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.vulkan.VulkanChecks;
import net.irisshaders.iris.vulkan.VulkanCommandBridge;
import net.irisshaders.iris.vulkan.VulkanShaderCompiler;
import net.irisshaders.iris.vulkan.VulkanSynchronization;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK12.*;

/** Expands Iris's existing single-sample attachment contents into every sample before the first draw. */
final class IrisMsaaSeedCopies implements AutoCloseable {
    private final VkDevice device;
    private final Map<Key, Long> pipelines = new HashMap<>();
    private long descriptorLayout;
    private long pipelineLayout;

    IrisMsaaSeedCopies(VkDevice device) {
        this.device = device;
        try (var stack = MemoryStack.stackPush()) {
            var binding = VkDescriptorSetLayoutBinding.calloc(1, stack).binding(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            var result = stack.mallocLong(1);
            VulkanChecks.check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType$Default().flags(KHRPushDescriptor.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR)
                    .pBindings(binding), null, result), "create Iris MSAA copy descriptor layout");
            descriptorLayout = result.get(0);
            VulkanChecks.check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType$Default().pSetLayouts(stack.longs(descriptorLayout)), null, result), "create Iris MSAA copy pipeline layout");
            pipelineLayout = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    void prepare(GpuFormat format, int samples, boolean depth) {
        pipelines.computeIfAbsent(new Key(format, samples, depth), this::createPipeline);
    }

    void copy(VkCommandBuffer command, GpuTextureView source, GpuTextureView destination, int samples, boolean depth) {
        var format = destination.texture().getFormat();
        long pipeline = pipelines.computeIfAbsent(new Key(format, samples, depth), this::createPipeline);
        int width = destination.getWidth(0);
        int height = destination.getHeight(0);
        long sourceView = ((VulkanGpuTextureView) source).vkImageView();
        long destinationView = ((VulkanGpuTextureView) destination).vkImageView();
        long sampler = ((VulkanGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)).vkSampler();
        Iris.getRenderBackend().sync(VulkanSynchronization.GRAPHICS, VulkanSynchronization.GRAPHICS_READS,
                VulkanSynchronization.GRAPHICS_WRITES);

        try (var stack = MemoryStack.stackPush()) {
            var attachments = VkRenderingAttachmentInfo.calloc(1, stack);
            attachments.get(0).sType$Default().imageView(destinationView).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            var rendering = VkRenderingInfo.calloc(stack).sType$Default().layerCount(1);
            rendering.renderArea().extent().set(width, height);
            if (depth) rendering.pDepthAttachment(attachments.get(0));
            else rendering.pColorAttachments(attachments);

            KHRDynamicRendering.vkCmdBeginRenderingKHR(command, rendering);
            vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdSetViewport(command, 0, VkViewport.calloc(1, stack).width(width).height(height).maxDepth(1));
            var scissor = VkRect2D.calloc(1, stack);
            scissor.get(0).extent().set(width, height);
            vkCmdSetScissor(command, 0, scissor);
            var image = VkDescriptorImageInfo.calloc(1, stack).imageView(sourceView)
                    .imageLayout(VK_IMAGE_LAYOUT_GENERAL).sampler(sampler);
            var write = VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstBinding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(image);
            KHRPushDescriptor.vkCmdPushDescriptorSetKHR(command, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout, 0, write);
            vkCmdDraw(command, 3, 1, 0, 0);
            KHRDynamicRendering.vkCmdEndRenderingKHR(command);
        }
    }

    private long createPipeline(Key key) {
        String prefix = switch (key.format().componentType()) {
            case UINT_8, UINT_16, UINT_32 -> "u";
            case SINT_8, SINT_16, SINT_32 -> "i";
            default -> key.format() == GpuFormat.RGB10A2_UINT ? "u" : "";
        };
        String declaration = key.depth() ? "" : "layout(location = 0) out " + prefix + "vec4 color;\n";
        String read = "texelFetch(source, ivec2(gl_FragCoord.xy), 0)";
        String write = key.depth() ? "gl_FragDepth = " + read + ".r;" : "color = " + read + ";";
        String fragment = "#version 450\nlayout(set = 0, binding = 0) uniform " + prefix + "sampler2D source;\n"
                + declaration + "void main() { " + write + " }";
        String vertex = """
                #version 450
                void main() {
                    vec2 corner = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
                    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
                }
                """;

        try (var stack = MemoryStack.stackPush(); var compiler = new VulkanShaderCompiler()) {
            long vertexModule = shaderModule(stack, compiler, PatchShaderType.VERTEX, vertex);
            long fragmentModule = 0L;
            try {
                fragmentModule = shaderModule(stack, compiler, PatchShaderType.FRAGMENT, fragment);
                var stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
                stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule).pName(stack.UTF8("main"));
                stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule).pName(stack.UTF8("main"));
                var rendering = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default();
                var colorBlend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
                int format = VulkanConst.toVk(key.format());
                if (key.depth()) {
                    rendering.depthAttachmentFormat(format);
                } else {
                    rendering.pColorAttachmentFormats(stack.ints(format));
                    colorBlend.pAttachments(VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(
                            VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT));
                }
                var info = VkGraphicsPipelineCreateInfo.calloc(1, stack).sType$Default().pNext(rendering)
                        .layout(pipelineLayout).pStages(stages)
                        .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
                        .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                                .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
                        .pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1))
                        .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                                .polygonMode(VK_POLYGON_MODE_FILL).lineWidth(1f))
                        .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default().rasterizationSamples(key.samples()))
                        .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                                .depthTestEnable(key.depth()).depthWriteEnable(key.depth()).depthCompareOp(VK_COMPARE_OP_ALWAYS))
                        .pColorBlendState(colorBlend).pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack)
                                .sType$Default().pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR)));
                var result = stack.mallocLong(1);
                VulkanChecks.check(vkCreateGraphicsPipelines(device, 0, info, null, result), "create Iris MSAA copy pipeline");
                return result.get(0);
            } finally {
                if (fragmentModule != 0) vkDestroyShaderModule(device, fragmentModule, null);
                vkDestroyShaderModule(device, vertexModule, null);
            }
        }
    }

    private long shaderModule(MemoryStack stack, VulkanShaderCompiler compiler, PatchShaderType stage, String source) {
        var code = compiler.compile("salt-iris-msaa-copy" + stage.extension, stage, source);
        try {
            var result = stack.mallocLong(1);
            VulkanChecks.check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default()
                    .pCode(code), null, result), "create Iris MSAA copy shader module");
            return result.get(0);
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    @Override
    public void close() {
        long[] owners = pipelines.values().stream().mapToLong(Long::longValue).toArray();
        pipelines.clear();
        long pipelineOwner = pipelineLayout;
        long descriptorOwner = descriptorLayout;
        pipelineLayout = descriptorLayout = 0;
        VulkanCommandBridge.deleteWhenDone(() -> {
            for (long owner : owners) vkDestroyPipeline(device, owner, null);
            if (pipelineOwner != 0) vkDestroyPipelineLayout(device, pipelineOwner, null);
            if (descriptorOwner != 0) vkDestroyDescriptorSetLayout(device, descriptorOwner, null);
        });
    }

    private record Key(GpuFormat format, int samples, boolean depth) {}
}
