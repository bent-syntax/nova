// The picture on its way from the user's programs to Windows' camera service. The service makes this memory when an app looks, and the helper fills it.
#pragma once
#include <windows.h>

#define SHARE_NAME L"Global\\NovaCamera"
#define CAMERA_NAME L"Nova Camera"
#define CAMERA_ID L"{7C1B6D3E-52A4-4F0E-9B61-3D2A8E50C7F4}"

const UINT32 SHARE_MAX = 2560 * 1440 * 3 / 2;       // the biggest picture, NV12
struct Share {
    volatile LONG n;                                // the newest picture is in place n % 3; 0: none yet
    volatile LONG beat;                             // goes up with every picture that an app gets
    struct { UINT32 w, h; } size[3];
    UINT32 empty[8];
};
static_assert(sizeof(Share) == 64, "the size of the start");
const UINT32 SHARE_SIZE = sizeof(Share) + 3 * SHARE_MAX;
inline BYTE* share_picture(Share* s, UINT32 i) { return (BYTE*)(s + 1) + i * SHARE_MAX; }
