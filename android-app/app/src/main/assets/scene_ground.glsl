// Road surface of the driving scene: photo textures projected on the ground with the same camera the
// vehicles were rendered with. Compiled once per scene; the app puts these lines in front:
//   #version 300 es, #define S <0 city, 1 sunset, 2 desert, 3 moon>, #define TAPS <motion blur samples>
precision highp float;uniform sampler2D sky,A,An,B,Bn;uniform float D,blur,pan,OY,T;uniform vec3 R,U,F,AM,PV;uniform float NT;uniform vec4 map;out vec4 o;
const vec3 C=vec3(-6.6,2.35,6.3);
float h1(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453);}
float ns(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);return mix(mix(h1(i),h1(i+vec2(1,0)),f.x),mix(h1(i+vec2(0,1)),h1(i+vec2(1,1)),f.x),f.y);}
float fb(vec2 p){return ns(p)*.55+ns(p*2.1+7.)*.3+ns(p*4.3+3.)*.15;}
vec3 skyAt(float x,float y,float l){vec2 z=vec2(textureSize(sky,0));return textureLod(sky,vec2(x+pan,clamp(y,1.,OY+223.))/z,l).rgb;}
vec4 tx(sampler2D t,vec2 uv,vec2 dx,vec2 dy,float sc){vec4 c=vec4(0);for(int i=0;i<TAPS;i++)c+=textureGrad(t,uv+vec2(0,(float(i)/float(TAPS-1)-.5)*blur/sc),dx,dy);return c/float(TAPS);}
float line(float x,float c,float w,float a){return smoothstep(w+a,w-a,abs(x-c));}
void main(){
 vec2 px=vec2(map.x+gl_FragCoord.x*map.z,map.y-gl_FragCoord.y*map.w);
 float th=.267949;vec3 d=normalize(F+R*((px.x/600.-1.)*th*1200./1047.)+U*((1.-(px.y-OY)/523.5)*th));
 float hz=OY+224.;if(d.y>-.0012){o=vec4(0.);return;}
 float t=-C.y/d.y;vec3 P=C+d*t;float Z=P.z+D,fog=1.-exp(-t*(S==3?.007:S==2?.0085:.014));
 vec2 g=vec2(P.x,Z);float sa=S==3?5.:3.,sb=S==3?17.:6.;
 vec2 ua=g/sa,ub=g/sb;vec2 ax=dFdx(ua),ay=dFdy(ua),bx=dFdx(ub),by=dFdy(ub);float fw=fwidth(P.x)*.75+.002,fz=fwidth(Z)+blur*.5+.01;
 vec3 a=tx(A,ua,ax,ay,sa).rgb,an=tx(An,ua,ax,ay,sa).rgb*2.-1.,b=tx(B,ub,bx,by,sb).rgb,bn=tx(Bn,ub,bx,by,sb).rgb*2.-1.;
 float big=fb(g*vec2(.35,.12)),wet=0.,water=0.;vec3 n=vec3(0,1,0),c;
 vec3 amb=S==0?AM:S==1?vec3(1.05,.74,.72):S==2?vec3(.5,.55,.6):vec3(.8,.86,1.05);
 vec3 L=normalize(S==0?vec3(.3,.7,-.4):S==1?vec3(.75,.32,-.55):S==2?vec3(.5,.6,-.6):vec3(.8,.3,-.35));
 float nearE=-8.6,farE=5.6;
 if(S==3){ 
  float nf=exp(-t*.045);n=normalize(vec3((an.x*1.2+bn.x*1.5)*nf,1.,-(an.y*1.2+bn.y*1.5)*nf));
  float df=max(dot(n,L),0.);c=mix(a,b,.5)*(.2+1.75*df)*amb*(.8+.4*big);
  float tr=0.;for(int i=0;i<4;i++){float xx=float(i)==0.?-.8:float(i)==1.?.8:float(i)==2.?3.1:4.7;tr+=line(P.x+.12*sin(Z*.11),xx,.13,.05+fw);}
  float tread=mix(.5+.5*sin(Z*24.),.5,clamp(fz*7.,0.,1.));c*=1.-clamp(tr,0.,1.)*(.22+.3*tread);
 }else{
  float lum=dot(a,vec3(.33));vec3 road=vec3(lum)*vec3(.98,1.,1.04);road=pow(road,vec3(1.25))*2.;
  float lx=abs(mod(P.x+1.75,3.5)-1.75);road*=1.-.2*exp(-pow((lx-.85)/.3,2.));road*=.78+.44*big;
  float seam=max(line(P.x,1.75+.05,.012,fw),line(P.x,-5.3,.012,fw));road*=1.-.3*seam;
  float wear=smoothstep(.1,.34,lum+big*.22);
  float dash=smoothstep(fz,-fz,abs(mod(Z,9.)-2.)-1.7),mk=(line(P.x,1.75,.065,fw)+line(P.x,-1.75,.065,fw))*dash+line(P.x,5.05,.075,fw);
  float ye=line(P.x,-5.25,.07,fw)+line(P.x,-5.5,.07,fw);
  n=normalize(vec3(an.x*.9,1.,-an.y*.9));float df=max(dot(n,L),0.);
  road*=.55+.75*df;road=mix(road,vec3(.8,.81,.78),clamp(mk,0.,1.)*(.5+.4*wear));road=mix(road,vec3(.85,.58,.12),clamp(ye,0.,1.)*(.5+.4*wear));
  float e=smoothstep(farE-.25,farE+.35,P.x+(big-.5)*1.1*float(S!=0));
  vec3 sn=normalize(vec3(bn.x*1.3,1.,-bn.y*1.3));vec3 side=b*(S==1?vec3(.62,.5,.42):vec3(.62,.52,.42))*(.3+1.1*max(dot(sn,L),0.))*(.7+.6*big);
  if(S!=0){c=mix(road,side,e);n=normalize(mix(n,sn,e));}else c=road;
  if(S==0){float pv=smoothstep(5.7,5.72,P.x);vec2 q=abs(fract(g/.8)-.5);float gl=max(smoothstep(.5-.02-fw,.5,q.x),smoothstep(.5-.02-fz,.5,q.y))*exp(-t*.06);
   vec3 pave=vec3(lum)*PV*(.7+.5*big)*(1.-.45*gl);c=mix(c,pave,pv);}
  if(S==1){water=smoothstep(12.,17.,P.x+(big-.5)*7.);}
  c*=amb;
  float pud=smoothstep(.5,.7,fb(g*vec2(.42,.17)+11.));wet=S==0?mix(.45,1.,pud)*mix(.3,1.,NT):S==1?mix(.12,.55,pud)*(1.-e):.09*(1.-e);
  c*=1.-.35*wet;
 }
 
 float fr=pow(1.-clamp(-d.y,0.,1.),4.);
 vec2 wv=vec2(ns(vec2(P.x*1.3,Z*.5+T*.6)),ns(vec2(P.x*1.9+9.,Z*.8-T*.5)))-.5;
 vec2 ds=mix(n.xz*vec2(70.,95.)*mix(1.,.35,wet),wv*vec2(46.,90.),water);
 float my=hz-(px.y-hz)*mix(.92,.7,water)+ds.y;vec3 rf=skyAt(px.x+ds.x,my,mix(mix(4.2,2.2,wet),1.6,water));
 if(water>0.)c=mix(c,rf*(.5+.5*fr)*vec3(.72,.78,.9)+vec3(.004,.008,.014),water);
 if(S==0)rf*=mix(vec3(.5),vec3(.42,.36,.36),smoothstep(5.7,5.8,P.x));
 c+=rf*wet*(.16+.95*fr)*(1.-water);
 if(S==0){ 
  vec3 al=c;float lm=0.,sp=0.;vec3 rd=reflect(d,normalize(vec3(n.x*.35,1.,n.z*.35)));
  for(int i=-3;i<5;i++){float lz=float(i)*24.-mod(D,24.);vec3 lp=vec3(5.6,4.3,lz),v=lp-P;float r2=dot(v,v);lm+=14./(r2)*max(normalize(v).y,0.);
   vec3 q=normalize(v);vec2 k=vec2(dot(rd,normalize(cross(q,vec3(0,1,0)))),rd.y-q.y);sp+=step(0.,dot(rd,q))*exp(-k.x*k.x*900.-k.y*k.y*26.);}
  c+=NT*al*lm*vec3(2.5,1.55,.7)*(1.-water)+NT*sp*vec3(1.,.62,.26)*(.12+.5*wet)*(1.-water)*smoothstep(9.,17.,t);
 }
 // The photo's own ground stays visible behind the road (it lies on the layer below)
 float seen=S==0?smoothstep(hz+112.,hz+52.,px.y)*smoothstep(5.72,6.6,P.x):0.;float al2=0.;
 vec3 hc=S==2?vec3(.085,.07,.055):S==3?vec3(.13,.09,.08):skyAt(px.x,OY+206.,6.);c=mix(c,hc*(S==0?mix(.92,.55,NT):S==1?.8:1.),fog*(S==3?.75:S==0?.85*(1.-smoothstep(5.72,6.6,P.x)):.85));
 
 if(d.x>0.&&S!=3){float bxp=S==0?5.7:S==1?7.4:7.6,tb=(bxp-C.x)/d.x;float y=C.y+tb*d.y,zb=C.z+tb*d.z+D;
  float fy=fwidth(y)+.004,fzz=max(blur*.6,.01)+tb*.0015;vec3 w=vec3(0);float al=0.;float fg=1.-exp(-tb*.013);
  if(S==0){ 
   al=smoothstep(.17+fy,.17-fy,y)*step(0.,y);float kb=smoothstep(-fzz-.02,fzz+.02,abs(mod(zb,2.)-1.)-.5);w=mix(vec3(.13,.12,.14),vec3(.8,.74,.76),mix(kb,.5,clamp(blur*1.1,0.,1.)))*(.75+.5*ns(vec2(zb*2.,y*9.)));float lm=0.;for(int i=-3;i<5;i++){float lz=float(i)*24.-mod(D,24.)+D;lm+=exp(-pow((zb-lz)/5.,2.));}w*=AM*.85+NT*lm*vec3(.9,.6,.32);}
  if(S==1){float beam=smoothstep(.17+fy,.17-fy,abs(y-.66)),pst=smoothstep(.07+fzz,.07,abs(mod(zb,4.)-2.))*step(y,.72)*step(0.,y)/(1.+blur*6.);al=max(beam,pst);
    float s=.5+.5*cos((y-.66)*37.);w=mix(vec3(.2,.17,.19),vec3(.78,.6,.55),s)*(.75+.35*ns(vec2(zb*.7,1.)));if(beam<.5)w=vec3(.2,.16,.17);}
  if(S==2){float ps=smoothstep(.055+fzz,.055,abs(mod(zb,12.)-6.))*smoothstep(.95+fy,.95-fy,y)*step(0.,y)/(1.+blur*5.);al=ps;w=y>.68&&y<.82?vec3(1.,.55,.15):vec3(.55,.57,.58);}
  w=mix(w,hc*(S==0?.6:.85),fg*.8);c=mix(c*(1.-seen),w,al);al2=al;}
 else c*=1.-seen;
 float edge=smoothstep(hz-1.,hz+1.,px.y);o=vec4(clamp(c,0.,1.),1.-seen*(1.-al2))*edge;}
