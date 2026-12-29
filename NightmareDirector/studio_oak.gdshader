shader_type spatial;
render_mode cull_disabled;
varying vec2 floor_pos;

float hash(vec2 p) {
    return fract(sin(dot(p, vec2(127.1,311.7))) * 43758.5453);
}
float noise2(vec2 p) {
    vec2 cell=floor(p);
    vec2 t=fract(p);
    t=t*t*(3.0-2.0*t);
    return mix(mix(hash(cell),hash(cell+vec2(1,0)),t.x),
               mix(hash(cell+vec2(0,1)),hash(cell+vec2(1,1)),t.x),t.y);
}
void vertex() {
    floor_pos=VERTEX.xz;
}
void fragment() {
    // Staggered long oak boards, fine directional grain and quiet seams.
    float row=floor(floor_pos.x/0.19);
    vec2 board=vec2(floor_pos.x/0.19, floor_pos.y/1.65+mod(row,3.0)/3.0);
    vec2 cell=floor(board);
    vec2 edge=min(fract(board),1.0-fract(board));
    float seam=min(smoothstep(0.006,0.028,edge.x),smoothstep(0.0008,0.004,edge.y));
    float tone=hash(cell)*0.11;
    float grain=noise2(vec2(floor_pos.x*95.0,floor_pos.y*2.5))*0.055;
    float broad=noise2(vec2(floor_pos.x*18.0,floor_pos.y*.85))*0.05;
    vec3 oak=mix(vec3(.34,.215,.122),vec3(.49,.323,.188),tone*5.0+grain*4.0+broad*3.0);
    ALBEDO=mix(oak*0.58,oak,seam);
    ROUGHNESS=.58;
    SPECULAR=.24;
}
