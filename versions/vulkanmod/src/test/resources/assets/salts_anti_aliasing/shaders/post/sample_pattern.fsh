#version 450
layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = vec4(vec3(float(gl_SampleID & 1)), 1.0);
}
