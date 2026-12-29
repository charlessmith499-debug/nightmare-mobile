shader_type spatial;
render_mode unshaded, cull_back;
uniform sampler2D reflection_image : filter_linear, repeat_disable;
void fragment() {
    vec2 uv=vec2(1.0-SCREEN_UV.x,SCREEN_UV.y);
    ALBEDO=texture(reflection_image,uv).rgb*vec3(.88,.91,.94);
}
