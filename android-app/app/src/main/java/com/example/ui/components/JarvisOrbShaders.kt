package com.example.ui.components

import com.example.model.JarvisPresenceState
import com.example.model.JarvisThemeId
import com.example.model.OrbShape

/**
 * Exact 1:1 port of the original suyogpawate-lab/jarvis GPU dust orb shaders (`web/index.html`)
 * and all 17 theme palettes / per-state tints (`jarvis_ui.py`).
 */
internal object JarvisOrbShaders {

    /** Matches `SHP` in web/index.html */
    fun shapeId(shape: OrbShape): Int = when (shape) {
        OrbShape.ORB -> 0
        OrbShape.CLOUD -> 1
        OrbShape.SUN -> 2
        OrbShape.SPIRAL -> 3
        OrbShape.PLASMA -> 4
        OrbShape.ECLIPSE -> 5
        OrbShape.MAGMA -> 6
        OrbShape.CRYSTAL -> 7
        OrbShape.PRISM -> 8
        OrbShape.PEARL -> 9
        OrbShape.RINGS -> 10
        OrbShape.REACTOR -> 11
        OrbShape.RADAR -> 12
        OrbShape.ATOM -> 13
        OrbShape.HEX -> 14
        OrbShape.WARP -> 15
        OrbShape.STORM -> 16
    }

    /** Matches `STI` in web/index.html */
    fun stateId(state: JarvisPresenceState): Int = when (state) {
        JarvisPresenceState.STANDBY -> 0
        JarvisPresenceState.LISTENING -> 1
        JarvisPresenceState.THINKING -> 2
        JarvisPresenceState.SPEAKING -> 3
        JarvisPresenceState.ALERT -> 4
    }

    /** Matches `TS` in web/index.html */
    fun phaseSpeed(state: JarvisPresenceState): Float = when (state) {
        JarvisPresenceState.STANDBY -> 0.35f
        JarvisPresenceState.LISTENING -> 0.80f
        JarvisPresenceState.THINKING -> 1.80f
        JarvisPresenceState.SPEAKING -> 1.40f
        JarvisPresenceState.ALERT -> 2.60f
    }

    private data class Rgb(val r: Float, val g: Float, val b: Float)
    private data class StateTint(val c0: Rgb, val c1: Rgb, val c2: Rgb)

    private fun rgb(r: Int, g: Int, b: Int) = Rgb(r.toFloat(), g.toFloat(), b.toFloat())
    private fun mix(a: Rgb, b: Rgb, m: Float) = Rgb(
        a.r + (b.r - a.r) * m,
        a.g + (b.g - a.g) * m,
        a.b + (b.b - a.b) * m
    )

    private val DEFAULT_ALERT = StateTint(
        c0 = rgb(104, 40, 40),
        c1 = rgb(255, 222, 212),
        c2 = rgb(52, 12, 12)
    )

    private data class DustThemeSpec(
        val alt: Rgb,
        val standby: StateTint,
        val listening: StateTint,
        val thinking: StateTint,
        val speaking: StateTint,
        val alert: StateTint = DEFAULT_ALERT
    )

    private data class CanvasPaletteSpec(
        val c1: Rgb,
        val c2: Rgb,
        val c3: Rgb
    )

    private val DUST_SPECS: Map<JarvisThemeId, DustThemeSpec> = mapOf(
        JarvisThemeId.EMERALD to DustThemeSpec(
            alt = rgb(110, 190, 235),
            standby = StateTint(rgb(44, 62, 56), rgb(190, 208, 200), rgb(14, 28, 24)),
            listening = StateTint(rgb(50, 84, 84), rgb(222, 246, 246), rgb(14, 38, 42)),
            thinking = StateTint(rgb(72, 62, 98), rgb(236, 226, 252), rgb(30, 22, 48)),
            speaking = StateTint(rgb(58, 82, 66), rgb(232, 241, 235), rgb(20, 42, 28))
        ),
        JarvisThemeId.ARC to DustThemeSpec(
            alt = rgb(130, 150, 255),
            standby = StateTint(rgb(30, 60, 72), rgb(170, 225, 240), rgb(8, 26, 32)),
            listening = StateTint(rgb(40, 96, 120), rgb(200, 244, 255), rgb(10, 40, 52)),
            thinking = StateTint(rgb(60, 80, 130), rgb(214, 226, 255), rgb(18, 28, 60)),
            speaking = StateTint(rgb(40, 110, 126), rgb(220, 250, 255), rgb(10, 48, 56))
        ),
        JarvisThemeId.SOLAR to DustThemeSpec(
            alt = rgb(255, 90, 40),
            standby = StateTint(rgb(70, 50, 22), rgb(230, 200, 150), rgb(30, 20, 6)),
            listening = StateTint(rgb(120, 84, 30), rgb(255, 236, 190), rgb(48, 32, 8)),
            thinking = StateTint(rgb(130, 70, 40), rgb(255, 214, 180), rgb(52, 24, 10)),
            speaking = StateTint(rgb(140, 100, 30), rgb(255, 244, 200), rgb(56, 40, 8)),
            alert = StateTint(rgb(110, 30, 30), rgb(255, 214, 200), rgb(56, 10, 10))
        ),
        JarvisThemeId.NEBULA to DustThemeSpec(
            alt = rgb(255, 110, 190),
            standby = StateTint(rgb(52, 38, 78), rgb(210, 190, 240), rgb(22, 14, 36)),
            listening = StateTint(rgb(84, 60, 130), rgb(236, 222, 255), rgb(34, 22, 56)),
            thinking = StateTint(rgb(60, 80, 140), rgb(214, 226, 255), rgb(16, 24, 56)),
            speaking = StateTint(rgb(100, 66, 150), rgb(244, 232, 255), rgb(40, 24, 64)),
            alert = StateTint(rgb(110, 36, 56), rgb(255, 214, 222), rgb(56, 10, 24))
        ),
        JarvisThemeId.GHOST to DustThemeSpec(
            alt = rgb(140, 165, 255),
            standby = StateTint(rgb(50, 54, 58), rgb(200, 205, 208), rgb(20, 22, 24)),
            listening = StateTint(rgb(80, 86, 92), rgb(232, 236, 238), rgb(30, 33, 36)),
            thinking = StateTint(rgb(70, 76, 96), rgb(220, 224, 240), rgb(26, 28, 42)),
            speaking = StateTint(rgb(100, 106, 112), rgb(246, 248, 250), rgb(40, 43, 46))
        ),
        JarvisThemeId.PLASMA to DustThemeSpec(
            alt = rgb(120, 150, 255),
            standby = StateTint(rgb(90, 30, 80), rgb(255, 170, 230), rgb(40, 10, 36)),
            listening = StateTint(rgb(140, 40, 120), rgb(255, 200, 245), rgb(54, 14, 48)),
            thinking = StateTint(rgb(60, 50, 150), rgb(210, 200, 255), rgb(22, 18, 60)),
            speaking = StateTint(rgb(190, 50, 150), rgb(255, 225, 250), rgb(70, 16, 56))
        ),
        JarvisThemeId.ECLIPSE to DustThemeSpec(
            alt = rgb(255, 232, 175),
            standby = StateTint(rgb(30, 50, 100), rgb(190, 210, 255), rgb(8, 14, 34)),
            listening = StateTint(rgb(50, 80, 170), rgb(215, 230, 255), rgb(10, 20, 56)),
            thinking = StateTint(rgb(80, 60, 170), rgb(220, 210, 255), rgb(22, 16, 60)),
            speaking = StateTint(rgb(70, 110, 220), rgb(235, 245, 255), rgb(14, 26, 70))
        ),
        JarvisThemeId.PEARL to DustThemeSpec(
            alt = rgb(100, 230, 215),
            standby = StateTint(rgb(80, 70, 90), rgb(235, 220, 235), rgb(26, 22, 30)),
            listening = StateTint(rgb(110, 90, 120), rgb(250, 235, 245), rgb(34, 28, 40)),
            thinking = StateTint(rgb(70, 100, 130), rgb(215, 235, 255), rgb(20, 28, 44)),
            speaking = StateTint(rgb(130, 100, 120), rgb(255, 240, 235), rgb(42, 30, 36))
        ),
        JarvisThemeId.MAGMA to DustThemeSpec(
            alt = rgb(210, 45, 35),
            standby = StateTint(rgb(90, 30, 15), rgb(255, 150, 70), rgb(32, 10, 4)),
            listening = StateTint(rgb(130, 45, 18), rgb(255, 185, 90), rgb(46, 14, 6)),
            thinking = StateTint(rgb(110, 35, 60), rgb(255, 170, 150), rgb(40, 12, 22)),
            speaking = StateTint(rgb(170, 70, 20), rgb(255, 225, 140), rgb(60, 24, 6))
        ),
        JarvisThemeId.CRYSTAL to DustThemeSpec(
            alt = rgb(190, 150, 255),
            standby = StateTint(rgb(50, 70, 100), rgb(200, 225, 250), rgb(14, 22, 34)),
            listening = StateTint(rgb(70, 110, 160), rgb(225, 242, 255), rgb(18, 32, 52)),
            thinking = StateTint(rgb(90, 80, 170), rgb(225, 215, 255), rgb(26, 22, 60)),
            speaking = StateTint(rgb(90, 140, 200), rgb(240, 250, 255), rgb(22, 40, 64))
        ),
        JarvisThemeId.PRISM to DustThemeSpec(
            alt = rgb(150, 200, 255),
            standby = StateTint(rgb(50, 50, 60), rgb(220, 225, 235), rgb(14, 14, 20)),
            listening = StateTint(rgb(70, 70, 85), rgb(240, 242, 250), rgb(18, 18, 26)),
            thinking = StateTint(rgb(60, 60, 90), rgb(235, 235, 255), rgb(16, 16, 34)),
            speaking = StateTint(rgb(80, 80, 95), rgb(250, 250, 255), rgb(22, 22, 30))
        )
    )

    private val CANVAS_PALETTES: Map<JarvisThemeId, CanvasPaletteSpec> = mapOf(
        JarvisThemeId.REACTOR to CanvasPaletteSpec(rgb(16, 100, 72), rgb(120, 255, 200), rgb(110, 200, 255)),
        JarvisThemeId.RADAR to CanvasPaletteSpec(rgb(70, 150, 20), rgb(200, 255, 90), rgb(120, 220, 255)),
        JarvisThemeId.ATOM to CanvasPaletteSpec(rgb(200, 60, 70), rgb(255, 215, 190), rgb(255, 205, 100)),
        JarvisThemeId.HEX to CanvasPaletteSpec(rgb(150, 70, 25), rgb(255, 195, 125), rgb(255, 235, 120)),
        JarvisThemeId.WARP to CanvasPaletteSpec(rgb(225, 70, 25), rgb(255, 235, 180), rgb(120, 180, 255)),
        JarvisThemeId.STORM to CanvasPaletteSpec(rgb(200, 170, 30), rgb(255, 255, 225), rgb(130, 170, 255))
    )

    /**
     * Exact port of `target(s)` in web/index.html lines 129-131.
     * Fills a 12-float array: [c0.rgb, c1.rgb, c2.rgb, alt.rgb] normalized to 0..1.
     */
    fun targetColors(theme: JarvisThemeId, state: JarvisPresenceState, out12: FloatArray) {
        val sid = shapeId(theme.shape)
        val a: Rgb
        val b: Rgb
        val c: Rgb
        val alt: Rgb

        if (sid >= 11) {
            val p = CANVAS_PALETTES[theme] ?: CANVAS_PALETTES.getValue(JarvisThemeId.REACTOR)
            val white = rgb(255, 255, 255)
            when (state) {
                JarvisPresenceState.ALERT -> {
                    a = rgb(170, 48, 48)
                    b = rgb(255, 170, 150)
                }
                JarvisPresenceState.THINKING -> {
                    a = p.c3
                    b = p.c2
                }
                JarvisPresenceState.SPEAKING -> {
                    a = mix(p.c1, p.c2, 0.5f)
                    b = mix(p.c2, white, 0.3f)
                }
                JarvisPresenceState.LISTENING -> {
                    a = mix(p.c1, p.c2, 0.35f)
                    b = p.c2
                }
                JarvisPresenceState.STANDBY -> {
                    a = p.c1
                    b = mix(p.c1, p.c2, 0.6f)
                }
            }
            c = Rgb(a.r * 0.07f, a.g * 0.07f, a.b * 0.07f)
            alt = p.c3
        } else {
            val spec = DUST_SPECS[theme] ?: DUST_SPECS.getValue(JarvisThemeId.EMERALD)
            val st = when (state) {
                JarvisPresenceState.STANDBY -> spec.standby
                JarvisPresenceState.LISTENING -> spec.listening
                JarvisPresenceState.THINKING -> spec.thinking
                JarvisPresenceState.SPEAKING -> spec.speaking
                JarvisPresenceState.ALERT -> spec.alert
            }
            a = st.c0
            b = st.c1
            c = st.c2
            alt = spec.alt
        }

        out12[0] = a.r / 255f; out12[1] = a.g / 255f; out12[2] = a.b / 255f
        out12[3] = b.r / 255f; out12[4] = b.g / 255f; out12[5] = b.b / 255f
        out12[6] = c.r / 255f; out12[7] = c.g / 255f; out12[8] = c.b / 255f
        out12[9] = alt.r / 255f; out12[10] = alt.g / 255f; out12[11] = alt.b / 255f
    }

    private const val VERTEX_PRECISION = "precision highp float;\n"

    private const val FRAGMENT_PRECISION = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
"""

    private const val GLSL_COMMON_BODY = """
uniform float t,now,gain,br,shp,stt,px,rbw,R,ps,rnd;
uniform vec2 res;
uniform vec3 c0,c1,c2,alt;
const float PI=3.14159265,P2=6.2831853;
float sq(float x){return x*x;}
float spow(float x,float e){return pow(max(x,1e-5),e);}
float h11(float x){return fract(sin(x*127.1)*43758.5453);}
vec2 rot(vec2 p,float a){float c=cos(a),s=sin(a);return vec2(p.x*c-p.y*s,p.x*s+p.y*c);}
float G(float x,float w){return exp(-x*x/(w*w));}
float ring(float r,float a,float w){return G(r-a,w);}
bool S(float v){return abs(shp-v)<.5;}
vec3 hsv(float h,float s,float v){vec3 k=clamp(abs(fract(h+vec3(0.,2./3.,1./3.))*6.-3.)-1.,0.,1.);return v*mix(vec3(1.),k,s);}
struct F{float d,mask,n,sh,f,cf,hue,hz;};
vec4 arcp(int i){
 if(i==0)return vec4(0.,1.,.79,1.);
 if(i==1)return vec4(2.3,.62,.79,1.);
 if(i==2)return vec4(4.1,.36,.79,1.);
 if(i==3)return vec4(1.,1.1,.63,-1.4);
 if(i==4)return vec4(4.,.7,.63,-1.4);
 return vec4(.5,.5,.93,.6);
}
float lines(vec2 p,float r,float th,float lw){
 float d=.14*(1.-smoothstep(.96,1.,r)),pu=.5+.5*sin(now*(abs(stt-3.)<.5?6.:1.6));
 if(S(11.)){
  d=max(d,.3*G(min(abs(p.x),abs(p.y)),lw)*step(mod(r*38.,3.),2.)*step(.16,r)*step(r,1.12));
  d=max(d,.5*ring(r,.97,lw));d=max(d,.35*ring(r,.86,lw));d=max(d,.45*ring(r,.72,lw));d=max(d,.3*ring(r,.5,lw));d=max(d,.9*ring(r,.3,lw));
  float ag=fract((th-t*.05)/P2*96.);d=max(d,.45*G(min(ag,1.-ag)*P2/96.*r,lw)*step(.75,r)*step(r,.8));
  for(int i=0;i<6;i++){vec4 q=arcp(i);d=max(d,step(mod(th-(q.x+t*q.w),P2),q.y)*ring(r,q.z,lw*1.6));}
  float cr=.09+.025*pu;d=max(d,step(r,cr)*(1.-.35*sq(r/cr)));d=max(d,(.6+.3*pu)*ring(r,.17,lw));d=max(d,.25*ring(r,.22,lw));
  if(abs(stt-3.)<.5){float rp=fract(now*.7);d=max(d,(1.-rp)*.8*ring(r,.2+.8*rp,lw));}
 }else if(S(12.)){
  d=max(d,.3*ring(r,.25,lw));d=max(d,.3*ring(r,.5,lw));d=max(d,.3*ring(r,.75,lw));d=max(d,.6*ring(r,.96,lw));
  float ag=fract(th/P2*72.);d=max(d,.5*G(min(ag,1.-ag)*P2/72.*r,lw)*step(.92,r)*step(r,.97));
  float a=t*1.8,tr=1.-mod(a-th,P2)/1.3;if(tr>0.)d=max(d,.9*tr*tr*step(r,.97));
  for(int i=0;i<9;i++){float fi=float(i),ba=h11(fi+1.)*P2,v=1.-mod(a-ba,P2)/(P2*.85);
   if(v>.1)d=max(d,v*G(length(p-(.25+.7*h11(fi+40.))*.96*vec2(cos(ba),sin(ba))),lw*2.5));}
  d=max(d,G(r,lw*2.));
 }else if(S(13.)){
  d=max(d,step(r,(.07+.02*pu)*.96));d=max(d,.5*ring(r,.14,lw));
  for(int i=0;i<3;i++){float fi=float(i),tilt=t*.12+fi*PI/3.,ea=t*(1.3+fi*.45)+fi*2.1;
   d=max(d,.28*G((length(rot(p,-tilt)/vec2(.96,.34))-1.)*.34,lw));
   for(int k=0;k<9;k++){float fk=float(k),a=ea-fk*.07;vec2 e=rot(vec2(.96*cos(a),.34*sin(a)),tilt);
    d=max(d,(k==0?1.:(1.-fk/9.)*.8)*G(length(p-e),lw*(k==0?3.:1.5)));}}
 }else if(S(14.)){
  vec2 q=p.yx*3.4,rr=vec2(1.,1.7320508),hh=rr*.5,a=mod(q,rr)-hh,b=mod(q-hh,rr)-hh,gv=dot(a,a)<dot(b,b)?a:b,ctr=(q-gv).yx/3.4;
  float ed=.5-max(abs(gv.x),dot(abs(gv),vec2(.5,.866))),w=.5+.5*sin(length(ctr)*14.-t*2.6);
  d=max(d,(.18+.82*w*w*w)*G(ed/3.4,lw)*step(r,.98));if(w>.75)d=max(d,G(length(p-ctr),lw*2.)*step(r,.98));
 }else if(S(15.)){
  float idx=floor((th+PI)/P2*64.),sa=(idx+.5+(h11(idx+3.)-.5)*.8)/64.*P2-PI,pp=fract(t*.5*(.5+h11(idx+90.))+h11(idx+50.));
  float rho=.72*(.08+1.05*pp*pp),ln=.72*(.03+.5*pp*pp);
  d=max(d,(.25+.75*pp)*step(rho,r)*step(r,rho+ln)*G(abs(sin(th-sa))*r,lw*1.2));
  float off=fract(t*.35);for(int k=0;k<6;k++){float f=(float(k)+off)/6.;d=max(d,(.2+.6*f)*ring(r,.85*spow(f,2.2),lw));}
  d=max(d,G(r,lw*2.5));
 }else{
  d=max(d,.3*ring(r,.96,lw));d=max(d,G(r,lw*3.));
  float nb=stt<.5?2.:stt<1.5?3.:stt<2.5?4.:stt<3.5?6.:7.,per=stt<.5?.45:stt<1.5?.3:stt<2.5?.2:stt<3.5?.09:.07,bk=floor(now/per);
  for(int b=0;b<7;b++){if(float(b)>=nb)break;float sd=h11(bk*31.+float(b)),an=sd*P2;vec2 dir=vec2(cos(an),sin(an));
   float f=dot(p,dir)/.96,lat=dot(p,vec2(-dir.y,dir.x));
   if(f>0.&&f<1.){float j=(sin(f*17.+sd*50.)*.5+sin(f*31.+sd*20.)*.5)*.1*(1.-f*.3);d=max(d,(1.-f*.5)*G(lat-j,lw*1.4));}}
 }
 return d;
}
F field(vec2 p){
 F o;o.d=0.;o.mask=0.;o.n=.5;o.sh=1.;o.f=0.;o.cf=0.;o.hue=0.;o.hz=0.;
 float inv=1./br,r0=length(p),r=r0*inv,th0=atan(p.y,p.x);
 if(shp>10.5){float d=lines(p,r0,th0,px*1.6);o.d=d;o.f=clamp(d,0.,1.);o.hz=o.f*.5;return o;}
 vec2 uv=p*inv;float th=th0;
 if(abs(stt-2.)<.5){float a=t*.9*(1.2-min(r,1.));uv=rot(uv,a);th+=a;}
 float u=uv.x,v=uv.y,re;
 if(S(1.))re=.86+.09*sin(3.*th+t*.5)+.06*sin(5.*th-t*.7)+.04*sin(9.*th+t);
 else if(S(2.))re=.46+.5*spow(abs(cos(4.*th+t*.2)),6.)+.03*sin(7.*th-t);
 else if(S(3.))re=.88+.04*sin(3.*th+t*.5);
 else if(S(4.))re=.9+.015*sin(6.*th+t);
 else if(S(5.))re=.82+.02*sin(5.*th-t*.6);
 else if(S(6.))re=.84+.06*sin(4.*th+t*.4)+.04*sin(7.*th-t*.5);
 else if(S(7.))re=.5+.42*spow(abs(cos(3.*th+t*.12)),3.);
 else if(S(8.))re=.9+.02*sin(4.*th+t*.8);
 else if(S(9.))re=.9;
 else re=.9+.02*sin(5.*th+t*.6);
 float mask=clamp((re+.12-r)/.42,0.,1.);if(mask<=0.)return o;
 float n=.5+.5*(.5*sin(u*5.1+t*.3+sin(v*3.3+t*.2)*1.7)+.3*sin(v*6.7-t*.25+sin(u*4.1)*1.3)+.2*sin((u+v)*9.3+t*.4));
 float rim=exp(-sq((r-re*.82)/.22)),wisp=0.,rip=0.,ex=0.,pb=0.;
 if(S(1.)&&u>-.1&&abs(v-.12)<.5)wisp=exp(-(sq((u-.52)/.38)+sq((v-.12-.14*sin(u*6.+t))/.09)))*(.55+.45*sin(u*15.+t*1.3));
 if(abs(stt-3.)<.5)rip=.12*sin(r*14.-now*9.);else if(abs(stt-1.)<.5)rip=.12*sin(r*12.+now*5.);
 if(S(10.))ex=.6*exp(-sq((mod(r*4.2-t*.15,1.)-.5)/.16))+.7*exp(-sq(r/.12));
 else if(S(2.))ex=.8*exp(-sq(r/.3));
 else if(S(3.))ex=.75*spow((cos(2.*th-r*7.+t*.5)+1.)/2.,3.)*exp(-r*1.2)+.7*exp(-sq(r/.12));
 else if(S(0.))ex=.45*exp(-(sq(u+.25)+sq(v+.25))/.1);
 else if(S(4.)){float fil=spow(abs(sin(5.*th+3.*sin(r*5.-t*1.2)+t*.4)),12.)+.7*spow(abs(sin(8.*th-2.*sin(r*4.+t)+t*.3)),16.);ex=1.4*fil*(1.-r*.45)+.9*exp(-sq(r/.16))-.25;}
 else if(S(5.))ex=-.7*exp(-spow(r/.52,8.))+.9*exp(-sq((r-.58)/.07))+.6*spow(abs(sin(8.*th+t*.5)),6.)*exp(-sq((r-.7)/.18));
 else if(S(9.)){pb=.5+.5*sin(v*9.+1.6*sin(u*3.+t*.4)+t*.3);ex=.55*pb*pb-.1+.8*exp(-(sq(u+.3)+sq(v+.3))/.05);}
 else if(S(6.)){float cc=abs(sin(u*6.+sin(v*4.+t*.3)*1.5+t*.2))*abs(sin(v*6.+sin(u*4.-t*.25)*1.5));ex=1.2*spow(min(1.,cc*2.5),1.5)-.55+.9*exp(-sq(r/.35));}
 else if(S(7.))ex=spow(abs(cos(3.*th+t*.12)),14.)*exp(-r*.9)+.6*exp(-sq((r-.34)/.05))+.7*exp(-sq(r/.12));
 else if(S(8.))ex=-.3*exp(-spow(r/.6,4.))+.5*exp(-sq((r-.82)/.09))+.7*exp(-(sq(u+.35)+sq(v+.4))/.04);
 float d=mask*(.16+.42*n*n+.5*rim+.7*wisp+rip+ex);
 float lit=cos(th0-(t*.12-2.3))*min(1.,r*1.5),sh=.58+.5*(.5+.5*lit);
 o.d=d;o.mask=mask;o.n=n;o.sh=sh;
 o.f=clamp((.2+.5*d+.6*wisp)*sh*(.85+.3*n),0.,1.);
 o.cf=S(9.)?clamp((pb*.6+(th0+PI)/P2*.4)*6.,0.,5.)/5.:clamp((r*.65+(.5-.5*lit)*.45)*5.5,0.,5.)/5.;
 o.hue=fract((th0+PI)/P2+t*.08+r*.15);
 o.hz=min(1.,mask*(.12+.3*n)*(.7+.5*sh)*24./11.);
 return o;
}
"""

    const val SPECK_VERTEX_SHADER = VERTEX_PRECISION + GLSL_COMMON_BODY + """
attribute vec4 a;
varying mediump vec3 vc;
void main(){
 float an=a.x*P2,rd=sqrt(a.y)*1.12,tr=fract(sin(dot(a.xy,vec2(12.9898,78.233)))*43758.5453);
 vec2 hp=vec2(cos(an),sin(an))*rd;
 vec2 p=hp+.03*vec2(sin(hp.y*3.1+t*.37+a.z*P2),cos(hp.x*2.7-t*.31+a.w*P2));
 F f=field(p);
 float dd=f.d*gain;if(stt>3.5)dd+=.15*h11(a.z*91.+rnd)-.05;
 if(dd<=.02||dd<tr){gl_Position=vec4(2.,2.,2.,1.);gl_PointSize=0.;vc=vec3(0.);return;}
 vec3 col=mix(c0,c1,f.f);
 if(shp>10.5)col=mix(c0,c1,f.f)*(.2+.8*f.f)+c1*.3*spow(f.f,4.);
 else if(stt<3.5){if(rbw>.5)col=hsv(f.hue,.62,1.)*(.22+.78*f.f)+.2*spow(f.f,3.);else col=mix(col,alt*(.35+.65*f.f),.6*f.cf);}
 vc=col*(.8+.2*sin(t*3.+a.w*40.))*.95;
 gl_Position=vec4(p.x*R*2./res.x,-p.y*R*2./res.y,0.,1.);
 gl_PointSize=ps*(.8+.5*a.w);
}
"""

    const val SPECK_FRAGMENT_SHADER = """
precision mediump float;
varying mediump vec3 vc;
void main(){gl_FragColor=vec4(vc,1.);}
"""

    const val HAZE_VERTEX_SHADER = VERTEX_PRECISION + """
attribute vec2 q;
void main(){gl_Position=vec4(q,0.,1.);}
"""

    const val HAZE_FRAGMENT_SHADER = FRAGMENT_PRECISION + GLSL_COMMON_BODY + """
void main(){
 vec2 p=vec2(gl_FragCoord.x-res.x*.5,res.y*.5-gl_FragCoord.y)/R;
 float hz;if(shp>10.5)hz=.12*(1.-smoothstep(.9,1.05,length(p)));else hz=field(p).hz;
 gl_FragColor=vec4(vec3(.039,.043,.047)+c2*hz,1.);
}
"""
}
