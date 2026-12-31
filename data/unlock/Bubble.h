// The status box of Nova on the sign-in screen. overlay.py draws it; this only puts the finished picture (premultiplied BGRA) at the top of the main screen.
// Clicks fall through, it never takes the focus, and it goes away by itself after 30 seconds. Made at the first picture, so without one nothing changes.
#pragma once
#include <windows.h>

class Bubble {
    HWND hwnd = nullptr; HANDLE thread = nullptr, ready = nullptr; DWORD id = 0;
    enum { SHOW = WM_APP + 1, HIDE, END };
    static LRESULT CALLBACK proc(HWND h, UINT m, WPARAM w, LPARAM l) {
        if (m == SHOW) { SetWindowPos(h, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOACTIVATE | SWP_SHOWWINDOW); SetTimer(h, 1, 30000, nullptr); return 0; }
        if (m == HIDE || m == WM_TIMER) { KillTimer(h, 1); ShowWindow(h, SW_HIDE); return 0; }
        if (m == END) { DestroyWindow(h); return 0; }
        if (m == WM_DESTROY) { PostQuitMessage(0); return 0; }
        return DefWindowProcW(h, m, w, l);
    }
    static DWORD WINAPI run(void* self) {
        auto* b = (Bubble*)self; HINSTANCE in = nullptr; GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT, (LPCWSTR)&proc, &in);
        WNDCLASSW c = {}; c.lpfnWndProc = proc; c.hInstance = in; c.lpszClassName = L"NovaBubble"; RegisterClassW(&c);
        b->hwnd = CreateWindowExW(WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE, c.lpszClassName, nullptr, WS_POPUP, 0, 0, 0, 0, nullptr, nullptr, in, nullptr);
        bool ok = b->hwnd != nullptr; SetEvent(b->ready);
        MSG m; while (ok && GetMessageW(&m, nullptr, 0, 0) > 0) DispatchMessageW(&m);
        UnregisterClassW(c.lpszClassName, in); return 0;   // the code can be unloaded after this
    }
public:
    static constexpr int MAX_W = 1800, MAX_H = 200;
    ~Bubble() { close(); }
    bool show(int w, int h, const BYTE* px) {   // px: w * h * 4 bytes, checked by the caller
        if (w < 1 || h < 1 || w > MAX_W || h > MAX_H) return false;
        if (!thread) {
            ready = CreateEventW(nullptr, TRUE, FALSE, nullptr); thread = ready ? CreateThread(nullptr, 0, run, this, 0, &id) : nullptr;
            if (thread) WaitForSingleObject(ready, INFINITE);
        }
        if (!hwnd) return false;
        BITMAPINFO bi = {}; bi.bmiHeader.biSize = sizeof bi.bmiHeader; bi.bmiHeader.biWidth = w; bi.bmiHeader.biHeight = -h; bi.bmiHeader.biPlanes = 1; bi.bmiHeader.biBitCount = 32;
        void* bits = nullptr; HDC dc = CreateCompatibleDC(nullptr); HBITMAP bmp = dc ? CreateDIBSection(nullptr, &bi, DIB_RGB_COLORS, &bits, nullptr, 0) : nullptr; bool ok = false;
        if (bmp) {
            memcpy(bits, px, (size_t)w * h * 4); HGDIOBJ old = SelectObject(dc, bmp);
            POINT at = {(GetSystemMetrics(SM_CXSCREEN) - w) / 2, -h / 10}, zero = {}; SIZE size = {w, h}; BLENDFUNCTION f = {AC_SRC_OVER, 0, 255, AC_SRC_ALPHA};   // a tenth: most of the shadow above the box may fall off
            ok = UpdateLayeredWindow(hwnd, nullptr, &at, &size, dc, &zero, 0, &f, ULW_ALPHA) != 0; SelectObject(dc, old); DeleteObject(bmp);
        }
        if (dc) DeleteDC(dc);
        return ok && PostMessageW(hwnd, SHOW, 0, 0);
    }
    void hide() { if (hwnd) PostMessageW(hwnd, HIDE, 0, 0); }
    void close() {
        if (thread) { if (hwnd) PostMessageW(hwnd, END, 0, 0); WaitForSingleObject(thread, INFINITE); CloseHandle(thread); thread = nullptr; hwnd = nullptr; }
        if (ready) { CloseHandle(ready); ready = nullptr; }
    }
};
