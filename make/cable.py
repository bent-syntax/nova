r"""The sound cable of Steam for call.ratel: gives both of its sides the same format, else calls hear it garbled. Run again when that happens: python make\cable.py"""
import ctypes,sys,uuid,struct
o=ctypes.oledll.ole32; o.CoInitialize(None)
G=lambda s:(ctypes.c_char*16).from_buffer_copy(uuid.UUID(s).bytes_le)
p=ctypes.c_void_p()
o.CoCreateInstance(G('870af99c-171d-4f9e-af0d-e63df40c2bc9'),None,23,G('f8679f50-850a-41cf-9c72-430f290290c8'),ctypes.byref(p))
vt=ctypes.cast(ctypes.cast(p,ctypes.POINTER(ctypes.c_void_p))[0],ctypes.POINTER(ctypes.c_void_p))
def call(i,*a): return ctypes.WINFUNCTYPE(ctypes.c_long,ctypes.c_void_p,*[type(x) for x in a])(vt[i])(p,*a)&0xffffffff
def fmt(ch,rate,bits,sub):
    al=ch*bits//8
    return ctypes.create_string_buffer(struct.pack('<HHIIHHHHI',65534,ch,rate,rate*al,al,bits,22,bits,{1:4,2:3}[ch])+uuid.UUID(sub).bytes_le,40)
PCM='00000001-0000-0010-8000-00aa00389b71'; FL='00000003-0000-0010-8000-00aa00389b71'
def set(id,ch,rate,bits):
    e=fmt(ch,rate,bits,PCM); m=fmt(ch,rate,32,FL)
    r=call(6,ctypes.c_wchar_p(id),ctypes.cast(e,ctypes.c_void_p),ctypes.cast(m,ctypes.c_void_p)); print(id[:12],ch,rate,bits,hex(r)); return r
if __name__=='__main__':
    set('{0.0.0.00000000}.{d3b7c2d6-ef36-412c-93fa-8d9f2c8bd21e}',2,48000,32)
    set('{0.0.1.00000000}.{61c5d547-4c05-4461-bf67-ed9e9e5e00e1}',2,48000,32)
