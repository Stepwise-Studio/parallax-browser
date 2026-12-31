#!/usr/bin/env python3
"""Original monochrome ASCII astronomy: physical geometry evaluated at character cells.
Nothing is raster-to-ASCII conversion. Every character, including moon, ring-band
and terrain density, is computed from mathematical equations on a text grid.
"""
import math as m,random,pathlib,struct,hashlib,argparse,gzip
import numpy as np
from PIL import Image,ImageDraw,ImageFont
ROOT=pathlib.Path(__file__).resolve().parent
TAU=2*m.pi
IDS=('rings','crescent','tempest','eclipse')
TITLES=('Rings of Vesper','The Terminator','Jovian Tempest','Syzygy')
QUOTES=('Fine ring bands / occlusion / moon orbit','Cratered crescent / companion moon','Turbulent belts / storm / moons','Eclipse / radiating corona / companion world')
FRAMES=96
RAMP=' .,:;-=+*#%@'
CELL_ASPECT=.57
FONT='/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf'
BACKGROUND_DARK=(16,16,16);INK_DARK=(233,233,233)
BACKGROUND_LIGHT=(246,246,246);INK_LIGHT=(20,20,20)
def smooth(a):
    a=np.clip(a,0,1);return a*a*(3-2*a)
def unit(a):
    x=np.asarray(a,np.float64);return x/np.linalg.norm(x)
def hash3(x,y,z,seed):
    x=x.astype(np.uint32);y=y.astype(np.uint32);z=z.astype(np.uint32)
    n=x*np.uint32(374761393)+y*np.uint32(668265263)+z*np.uint32(2246822519)+np.uint32((seed*3266489917)&0xffffffff)
    n=(n^(n>>13))*np.uint32(1274126177)
    return (n^(n>>16)).astype(np.float64)/4294967295.0
def noise(x,y,z,seed):
    a,b,c=np.floor(x),np.floor(y),np.floor(z)
    u,v,w=smooth(x-a),smooth(y-b),smooth(z-c)
    def n(dx,dy,dz):return hash3(a+dx,b+dy,c+dz,seed)
    return ((n(0,0,0)*(1-u)+n(1,0,0)*u)*(1-v)+(n(0,1,0)*(1-u)+n(1,1,0)*u)*v)*(1-w)+((n(0,0,1)*(1-u)+n(1,0,1)*u)*(1-v)+(n(0,1,1)*(1-u)+n(1,1,1)*u)*v)*w
def fbm(x,y,z,f,seed,octaves=4):
    out=np.zeros_like(x);gain=1.;total=0
    for i in range(octaves):
        out+=gain*noise(x*f,y*f,z*f,seed+i*31);total+=gain;f*=2.12;gain*=.52
    return out/total
def ramp(value):
    return np.array(list(RAMP),dtype='<U1')[np.clip(np.round(value*(len(RAMP)-1)),0,len(RAMP)-1).astype(int)]
def make_coords(cols,rows):
    yy,xx=np.mgrid[0:rows,0:cols]
    # Character cells take approximately 0.57 of their height in width.
    # Normalize coordinate units against exactly 21 rows, retain actual cell geometry.
    scale=21/rows
    x=(xx+.5-cols/2)*CELL_ASPECT*scale
    y=(yy+.5-rows/2)*scale
    return x,y,xx,yy
def starfield(cols,rows,phase,seed):
    rng=random.Random(seed+cols*8+rows)
    out=np.full((rows,cols),' ',dtype='<U1')
    # Low number of stars, with deliberate contrast; these are characters, not pixels.
    for i in range(round(cols*rows*.023)):
      c=rng.randrange(cols);r=rng.randrange(rows)
      if out[r,c]!=' ':continue
      density=rng.random()
      out[r,c]='.' if density<.68 else ':' if density<.82 else '+' if density<.94 else '*'
      if density>.90 and (phase+i*.87)%(TAU)<.38:out[r,c]='.'
    return out
def sphere_fields(X,Y,cx,cy,r,light,material,seed,phase=0, ring=None):
    x=(X-cx)/r;y=(Y-cy)/r;rho2=x*x+y*y;z=np.sqrt(np.maximum(0,1-rho2))
    inner=rho2<=1; L=unit(light)
    ndot=x*L[0]+y*L[1]+z*L[2]
    # Rotate texture slowly on its spherical coordinates, keeping illumination fixed.
    angle=.09*m.sin(phase)
    tx=x*m.cos(angle)+z*m.sin(angle); tz=-x*m.sin(angle)+z*m.cos(angle)
    if material in ('ringed','gas'):
      n=fbm(tx,y,tz,7,seed,5); fine=fbm(tx*1.1,y*1.7,tz,19,seed+81,4)
      lat=tx*.15+y*.98
      warplat=lat+(n-.5)*.060+(fine-.5)*.018
      band=.50+.30*np.sin(warplat*17+1.2*n)+.12*np.sin(warplat*37+1.4*fine)+.035*np.sin(warplat*68+fine)
      texture=.43+.37*band+.14*(n-.5)+.075*(fine-.5)
      if material=='gas':
        texture+=.16*np.exp(-((lat+.03)/.16)**2)-.16*np.exp(-((lat-.28)/.12)**2)
        texture+=.08*np.sin(warplat*11+1.1)+.09*np.sin(warplat*31+highphase(phase))
        dx=(tx+.27)/.30; dy=(y-.27)/.15
        rr=np.sqrt(dx*dx+dy*dy);theta=np.arctan2(dy,dx)
        cyclone=.53+.29*np.sin(14*rr+3*theta+2*n)+.14*np.sin(30*rr+6*theta+3*fine)
        mix=1-smooth((rr-.2)/.9)
        texture=texture*(1-mix*.91)+cyclone*mix*.91
      else:
        texture+=.12*np.exp(-((lat+.08)/.33)**2)
    else:
      n=fbm(tx,y,tz,5,seed,5);mnr=fbm(tx+.13*(n-.5),y,tz,14,seed+8,4)
      texture=.43+.45*n+.23*(mnr-.5)
      # raised angular crater rims and hollow basins evaluated on the sphere
      rng=random.Random(seed+282)
      for i in range(21):
        vec=unit([rng.gauss(0,1) for _ in range(3)])
        radius=rng.uniform(.16,.31) if i<7 else rng.uniform(.06,.20)
        chord=np.sqrt(np.maximum(0,2*(1-np.clip(tx*vec[0]+y*vec[1]+tz*vec[2],-1,1))))
        q=chord/radius
        rim=np.exp(-((q-.86)/.18)**2)
        depression=1-smooth((q-.58)/.30)
        texture+=rim*.28-depression*.23
      texture+=.11*np.sin(43*tx + 11*mnr)
    intensity=np.clip(texture,0.18,1.0)*(np.maximum(ndot,0)**.53)
    intensity+=.055*np.clip(texture,0,1)
    if ring is not None:
        eu,ev,n,inner_r,outer_r=ring
        den=np.dot(n,L)
        if abs(den)>.01:
          t=-(n[0]*x+n[1]*y+n[2]*z)/den
          ix=x+t*L[0];iy=y+t*L[1];iz=z+t*L[2]
          u=ix*eu[0]+iy*eu[1]+iz*eu[2];v=ix*ev[0]+iy*ev[1]+iz*ev[2]
          rr=np.sqrt(u*u+v*v)
          shadow=(t>0)*smooth((rr-inner_r)/.07)*(1-smooth((rr-outer_r+.03)/.07))
          intensity*=1-.64*shadow
    # A textured bright limb rather than a solid outline; dark limb is a pinprick only.
    edge=(rho2>.83)&inner
    lit_edge=edge&(ndot>.20)
    intensity+=lit_edge*.065
    subtle_edge=edge&(ndot<=.20)&(ndot>-.5)
    intensity+=subtle_edge*.075
    intensity+=((rho2>.91)&inner&(ndot<-.10))*.035
    chars=ramp(np.clip(intensity*1.15,0,1))
    return chars,inner,z
def highphase(phase):return .23*m.sin(phase)
def render_ringed(X,Y,cols,rows,phase,base):
    r=6.8;cx=-1.1;cy=.0;L=unit([-.66,-.38,.63])
    # Tilt of actual ring plane in screen space; draw far and near portions separately.
    roll=-.19;tilt=.43;cr,sr=m.cos(roll),m.sin(roll);s=m.sqrt(1-tilt*tilt)
    eu=np.array([cr,sr,0]);ev=np.array([-sr*tilt,cr*tilt,s]);normal=unit(np.cross(eu,ev))
    px=(X-cx)/r;py=(Y-cy)/r
    u=px*cr+py*sr;v=(px*-sr+py*cr)/tilt
    z=v*s;rr=np.sqrt(u*u+v*v);ang=np.arctan2(v,u)
    # True concentric paths rendered at monospaced cell resolution. Distance
    # to each projected circular arc uses the analytic gradient of radial
    # coordinate, so thin rings remain coherent even at the highly inclined
    # plane rather than turning into aliasing noise.
    lane_centers=np.array([1.30,1.50,1.73,2.04,2.28,2.53])
    lane_strength=np.array([.60,.78,.52,.93,.66,.87])
    safe_rr=np.maximum(rr,.0001)
    radial_grad_x=(u*cr+v*(-sr)/tilt)/safe_rr
    radial_grad_y=(u*sr+v*cr/tilt)/safe_rr
    # one text cell measured in physical row units, normalized by body radius
    cell=21/rows/r
    cell_radial_width=np.sqrt((radial_grad_x*CELL_ASPECT)**2+radial_grad_y**2)*cell
    dist=np.stack([abs(rr-c)/np.maximum(cell_radial_width,.005) for c in lane_centers],axis=-1)
    lane=np.argmin(dist,axis=-1); nearest=np.min(dist,axis=-1)
    annulus=(nearest<.92)&(rr>1.22)&(rr<2.65)
    dot=px*L[0]+py*L[1]+z*L[2]
    closest=px*px+py*py+z*z-dot*dot
    shadow=(dot<0)*(1-smooth((closest-.90)/.17))
    coverage=1-smooth((nearest-.28)/.64)
    lit_lane=(.68+.32*np.cos(ang+.8)**2)
    ring_int=np.clip((.28+.76*lane_strength[lane])*coverage*(1-.86*shadow)*lit_lane,0,1)
    du=-np.sin(ang);dv=np.cos(ang)*tilt
    sx=du*cr-dv*sr;sy=du*sr+dv*cr
    # Real cell tangent: one column is ~.57 of a row. Directional linework,
    # double horizontal marks at peak optical density, dots for diffuse dust.
    slope=abs(sy*CELL_ASPECT)/(abs(sx)+.0001)
    tangent=np.where(slope<.27,'-',np.where(slope<1.5,np.where(sx*sy>0,'\\','/'),'|'))
    ring_chars=np.where(ring_int>.22,tangent,np.where(ring_int>.07,'.',' '))
    ring_chars=np.where((slope<.27)&(ring_int>.72),'=',ring_chars)
    ring_chars=np.where((ring_int>.08)&(ring_int<.23)&(nearest<.48),':',ring_chars)
    # Restrained secondary dusty annuli between brighter arcs. They remain
    # low-opacity punctuation, never fill the ring gaps or cross the planet.
    dust=((rr>1.40)&(rr<1.68))|((rr>1.99)&(rr<2.13))|((rr>2.39)&(rr<2.49))
    dust=dust&(~annulus)&(shadow<.7)
    ring_chars=np.where(dust&((np.floor(X*7+Y*5).astype(int)%3)==0),'.',ring_chars)
    annulus=annulus|dust
    out=base.copy()
    out[annulus&(z<0)]=ring_chars[annulus&(z<0)]
    chars,inside,sphereZ=sphere_fields(X,Y,cx,cy,r,L,'ringed',91,phase,ring=(eu,ev,normal,1.22,2.65))
    out[inside]=chars[inside]
    foreground=annulus&(z>=0)&((~inside)|(z>sphereZ))
    out[foreground]=ring_chars[foreground]
    # Two moons orbit a little, are separately shaded and naturally occluded at an overlap.
    moon(out,X,Y,20.4*m.cos(.18+.10*m.sin(phase)),3.5*m.sin(.18+.10*m.sin(phase))+1.0,1.45,L,165,phase)
    moon(out,X,Y,-19.6+1.1*m.sin(phase+.8),-3.3+.36*m.sin(phase),.82,L,812,phase)
    return out
def moon(out,X,Y,x,y,r,light,seed,phase):
    c,mk,_=sphere_fields(X,Y,x,y,r,light,'rock',seed,phase)
    out[mk]=c[mk]
def render_crescent(X,Y,cols,rows,phase,base):
    out=base.copy();L=unit([-.87,-.40,.13])
    cx=-3.7;cy=0;r=9.65
    chars,mask,_=sphere_fields(X,Y,cx,cy,r,L,'rock',653,phase)
    out[mask]=chars[mask]
    # Deliberate visible crater relief. The rims are ASCII characters on the
    # same projected hemisphere; their shaded centres remain lower-density.
    for pcx,pcy,prx,pry in [(-.51,-.21,.19,.18),(-.56,.40,.14,.13),(-.29,.02,.095,.095)]:
      xx=((X-cx)/r-pcx)/prx; yy=((Y-cy)/r-pcy)/pry
      rad=np.sqrt(xx*xx+yy*yy); crater=(rad<1.03)&mask
      rim=(rad>.66)&crater
      interior=crater&(~rim)
      out[interior]=np.where(out[interior]==' ',' ',':')
      out[rim]=np.where(xx[rim]<.15,'O','o')
    # Fine atmospheric scatter: thin dotted arc just outside the sun-facing crescent.
    dx=(X-cx)/r;dy=(Y-cy)/r;rho=np.sqrt(dx*dx+dy*dy)
    outer=(rho>1)&(rho<1.06)&(dx*L[0]+dy*L[1]>.55)
    out[outer]='.'
    moon(out,X,Y,11.8+.8*m.sin(phase),1.1+.8*m.cos(phase),3.05,[-.77,-.39,.48],442,phase)
    moon(out,X,Y,19.4-.6*m.sin(phase+.45),-5.9,.7,[-.8,-.3,.4],220,phase)
    return out
def render_gas(X,Y,cols,rows,phase,base):
    out=base.copy(); L=unit([-.69,-.34,.63])
    cx=0.35;cy=0;r=9.8
    chars,inside,_=sphere_fields(X,Y,cx,cy,r,L,'gas',824,phase)
    out[inside]=chars[inside]
    moon(out,X,Y,-17.0+.9*m.sin(phase),-4.7+.6*m.cos(phase),1.8,L,503,phase)
    moon(out,X,Y,16.2+.8*m.sin(phase+.5),2.3+.7*m.cos(phase+.5),1.25,[-.72,-.26,.53],522,phase)
    moon(out,X,Y,20.6-.4*m.sin(phase),-2.7+.45*m.cos(phase),.6,L,199,phase)
    return out
def render_eclipse(X,Y,cols,rows,phase,base):
    out=base.copy();cx=-5.2;cy=-.2;r=7.7
    nx=(X-cx)/r;ny=(Y-cy)/r;rho=np.sqrt(nx*nx+ny*ny);angle=np.arctan2(ny,nx)
    # Exact eclipsing silhouette, sharply lit chromosphere and character corona.
    # The intensity flares only in deliberate, slowly drifting angular groups.
    k=np.maximum(rho-1,0)
    beams=(.5+.5*np.cos(7*angle+.18*m.sin(phase)+.65))**6
    filaments=(.5+.5*np.cos(19*angle+.22*m.sin(phase*.9)+1.1))**4
    rim=np.exp(-k*12)
    corona=.98*rim+.31*np.exp(-k*4.7)*beams+.22*np.exp(-k*7.2)*filaments
    zone=(rho>=.96)&(rho<1.58)
    out[zone]=ramp(np.clip(corona[zone],0,1))
    out[rho<.96]=' '
    # Only a whisper of near-side relief. The shadow remains deliberate negative space.
    chars,inside,_=sphere_fields(X,Y,cx,cy,r,[-.43,-.38,-.82],'rock',877,phase)
    near=(rho<.96)&inside&(nx<-.48)&(ny<-.40)
    out[near]=chars[near]
    moon(out,X,Y,12.7+.7*m.sin(phase),-1.7+.7*m.cos(phase),3.72,[-.71,-.36,.49],598,phase)
    moon(out,X,Y,19.0+.5*m.sin(phase+.8),1.65,1.25,[-.72,-.25,.56],112,phase)
    return out

def text_frame(name,cols,rows,frame=0):
    phase=TAU*(frame%FRAMES)/FRAMES
    x,y,xx,yy=make_coords(cols,rows)
    base=starfield(cols,rows,phase,37+IDS.index(name)*43)
    if name=='rings':grid=render_ringed(x,y,cols,rows,phase,base)
    elif name=='crescent':grid=render_crescent(x,y,cols,rows,phase,base)
    elif name=='tempest':grid=render_gas(x,y,cols,rows,phase,base)
    elif name=='eclipse':grid=render_eclipse(x,y,cols,rows,phase,base)
    else:raise ValueError(name)
    return [''.join(row) for row in grid]
def render_grid(lines,width=1200,theme='dark'):
    cols=len(lines[0]);rows=len(lines)
    # Use a monospaced font, fixed cells, no color gradation per cell. Actual characters remain legible.
    bg,fg=(BACKGROUND_DARK,INK_DARK) if theme=='dark' else (BACKGROUND_LIGHT,INK_LIGHT)
    fontsize=max(1,round(width/(cols*.602)));font=ImageFont.truetype(FONT,fontsize)
    glyph_width=font.getlength('M');line_h=round(fontsize*1.02)
    height=line_h*rows+6
    im=Image.new('RGB',(width,height),bg);d=ImageDraw.Draw(im)
    x=(width-glyph_width*cols)/2
    for i,line in enumerate(lines):
      d.text((x,3+round(fontsize*.82)+i*line_h),line,fill=fg,font=font,anchor='ls',stroke_width=0)
    return im

def board(grids,out):
    # Show actual glyph proportions, never squash the desktop grid.
    im=Image.new('RGB',(1320,3040),(16,16,16));d=ImageDraw.Draw(im)
    def f(s):return ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf',s)
    def fm(s):return ImageFont.truetype(FONT,s)
    d.text((44,34),'PARALLAX / MONOCHROME ASTRONOMY',font=fm(21),fill='#bcbcbc')
    d.text((40,79),'A universe made of type.',font=f(58),fill='#f1f1f1')
    d.text((43,152),'Actual ASCII characters, computed from light, orbital geometry and noise.',font=f(21),fill='#bcbcbc')
    for i,name in enumerate(IDS):
      y=208+i*690
      d.rounded_rectangle((32,y,1288,y+675),radius=23,fill='#212121',outline='#383838')
      d.text((54,y+15),f'0{i+1}  {TITLES[i]}',font=f(29),fill='#eeeeee')
      d.text((845,y+21),QUOTES[i],font=f(17),fill='#a6a6a6')
      big=render_grid(grids[name],1050,'dark')
      im.paste(big,(135,y+58))
      # A separate native-size pair, unchanged character proportions.
      for j,theme in enumerate(['dark','light']):
        sample=render_grid(text_frame(name,64,17,0),1080,theme)
        target=(360,round(sample.height/3))
        sample=sample.resize(target,Image.Resampling.LANCZOS)
        im.paste(sample,(74+390*j,y+517))
      d.text((868,y+526),'Actual monospaced glyphs',font=fm(17),fill='#dedede')
      d.text((868,y+553),'96 × 25 cells',font=fm(17),fill='#aaaaaa')
      d.text((868,y+580),'64 × 17 mobile-size proof',font=fm(16),fill='#aaaaaa')
    d.text((44,2996),'Procedural concept renders; no raster textures, no external imagery, no Android screenshot.',font=fm(16),fill='#a9a9a9')
    im.save(out)
def assets(out):
    # ASCII only; compressed precomputed glyph grids. A 48-phase cycle exactly
    # matches the approved motion previews. The smallest variant comes first
    # so static chooser previews need only decode one frame.
    out.mkdir(parents=True,exist_ok=True)
    sizes=((48,13),(64,17),(96,25))
    for name in IDS:
      payload=bytearray(b"PARASC02")+struct.pack(">B",len(sizes))
      for cols,rows in sizes:
        payload+=struct.pack(">BBB",cols,rows,FRAMES//2)
        for frame in range(0,FRAMES,2):
          grid=text_frame(name,cols,rows,frame)
          assert len(grid)==rows and all(len(line)==cols for line in grid)
          payload+="".join(grid).encode("ascii")
      (out/(name+".bin")).write_bytes(gzip.compress(payload,compresslevel=9,mtime=0))

def main():
    ap=argparse.ArgumentParser();ap.add_argument('--out',type=pathlib.Path,default=ROOT);ap.add_argument('--animate',action='store_true');ap.add_argument('--assets',action='store_true');args=ap.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    if args.assets:
      assets(args.out);return
    grids={}
    for name in IDS:
      grid=text_frame(name,96,25,0);grids[name]=grid;(args.out/(name+'.txt')).write_text('\n'.join(grid)+'\n')
      for theme in ['dark','light']:render_grid(grid,1200,theme).save(args.out/(name+'-'+theme+'.png'))
      if args.animate:
        frames=[render_grid(text_frame(name,96,25,i),720,'dark').convert('P',palette=Image.Palette.ADAPTIVE,colors=32) for i in range(0,FRAMES,2)]
        frames[0].save(args.out/(name+'.gif'),save_all=True,append_images=frames[1:],duration=125,loop=0,optimize=True,disposal=1)
    board(grids,args.out/'ascii-space-board.png')
if __name__=='__main__':main()
