# python light.py light.json: the light of the two rooms (../light/night.glsl, day.glsl) as nine numbers a colour, for the live pass: ui/CarParts.kt and live.js. Again when a room changes.
import numpy as np, json, sys
def soft(p,q,lo,hi,s):
    ss=lambda a,b,x:(lambda t:t*t*(3-2*t))(np.clip((x-a)/(b-a),0,1)); f=lambda v,l,h:ss(l-s,l+s,v)*(1-ss(h-s,h+s,v)); return f(p,lo[0],hi[0])*f(q,lo[1],hi[1])
def mixs(a,b,x): t=np.clip((x-a)/(b-a),0,1); return t*t*(3-2*t)
def night(d):
    x,y,z=d.T; m=lambda a,b,t:np.array(a)[None]*(1-t[:,None])+np.array(b)[None]*t[:,None]; v=lambda c,t:np.array(c)[None]*t[:,None]; e=1e-9
    c=m((.012,.016,.026),(.036,.050,.082),mixs(-.05,.9,y))+v((.024,.034,.058),np.exp(-abs(y)*5))+v((.016,.024,.042),1-mixs(-.4,0,y))
    k=y>.05; c+=v((1.55,1.78,2.25),k*soft(x/np.where(k,y,1),z/np.where(k,y,1),(-1.8,-1.35),(1.8,-.35),.62)); k=z<-.05; c+=v((2.5,2.9,3.8),k*soft(x/np.where(k,-z,1),y/np.where(k,-z,1),(-2.6,.12),(2.6,.34),.16))
    k=z>.05; q=np.where(k,z,1); c+=v((.95,1.04,1.22),k*soft(x/q,y/q,(-2.2,.42),(-.5,1.15),.55)); c+=v((.42,.48,.60),k*np.exp(-((y/q-.10)/.11)**2)*(1-mixs(1.6,3.4,abs(x/q)))); return c
def day(d):
    x,y,z=d.T; m=lambda a,b,t:np.asarray(a).reshape(-1,3)*(1-t[:,None])+np.array(b)[None]*t[:,None]; v=lambda c,t:np.array(c)[None]*t[:,None]
    c=m((.20,.225,.265),(.80,.85,.93),mixs(-.05,.85,y)); c=m(c,(.40,.42,.455),1-mixs(-.60,-.12,y))
    k=y>.05; q=np.where(k,y,1); c+=v((1.75,1.76,1.76),k*soft(x/q,z/q,(-1.8,-1.2),(1.8,.15),.60)); k=z>.05; q=np.where(k,z,1); c+=v((1.35,1.33,1.28),k*soft(x/q,y/q,(-2.2,.45),(-.4,1.20),.50)); c+=v((.34,.34,.34),k*np.exp(-((y/q-.10)/.09)**2)); k=z<-.05; q=np.where(k,-z,1); c+=v((1.0,1.04,1.10),k*soft(x/q,y/q,(-2.6,.12),(2.6,.38),.16)); return c
n=60000; i=np.arange(n); y=1-2*(i+.5)/n; r=np.sqrt(1-y*y); a=np.pi*(3-np.sqrt(5))*i; D=np.stack([np.cos(a)*r,y,np.sin(a)*r],1); w=4*np.pi/n
c0,c1,c2,c3,c4=.282095,.488603,1.092548,.315392,.546274; x,yy,z=D.T
B=np.stack([np.full(n,c0),c1*yy,c1*z,c1*x,c2*x*yy,c2*yy*z,c3*(3*z*z-1),c2*x*z,c4*(x*x-yy*yy)],1); A=np.array([1,2/3,2/3,2/3,.25,.25,.25,.25,.25]); K=np.array([c0,c1,c1,c1,c2,c2,c3,c2,c4])
out={}
for name,f in (('night',night),('day',day)):
    L=f(D); co=(B[:,:,None]*L[:,None,:]).sum(0)*w; q=co*A[:,None]*K[:,None]; out[name]=[round(float(v),5) for v in q.reshape(-1)]
    t=D[::7001]; ex=np.array([(np.maximum(D@u,0)[:,None]*L).sum(0)*w/np.pi for u in t]); ap=np.array([(q*np.array([1,u[1],u[2],u[0],u[0]*u[1],u[1]*u[2],3*u[2]**2-1,u[0]*u[2],u[0]**2-u[1]**2])[:,None]).sum(0) for u in t]); print(name,'worst',np.abs(ex-ap).max().round(3),'of',ex.max().round(2))
json.dump(out,open(sys.argv[1],'w'))
