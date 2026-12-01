#include <windows.h>
#include <commdlg.h>
#include <commctrl.h>
#include <d2d1.h>
#include <dwrite.h>
#include <wincodec.h>
#include <wrl/client.h>
#include <algorithm>
#include <filesystem>
#include <fstream>
#include <memory>
#include <string>
#include <thread>
#include <vector>

#pragma comment(linker, "\"/manifestdependency:type='win32' name='Microsoft.Windows.Common-Controls' version='6.0.0.0' processorArchitecture='*' publicKeyToken='6595b64144ccf1df' language='*'\"")

using Microsoft::WRL::ComPtr;
namespace fs = std::filesystem;

constexpr UINT coreLine = WM_APP + 1;
constexpr int chatsButton = 1, nearbyButton = 2, attachButton = 3, sendButton = 4;
constexpr unsigned ink = 0x17202f, muted = 0x566274, accent = 0x234bd1;
constexpr unsigned blue = 0xe1eafe, grey = 0xf0f2f6, sidebar = 0xf3f5f9;

std::wstring fromUtf8(const std::string& value) {
    if (value.empty()) return {};
    const auto count = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), int(value.size()), nullptr, 0);
    std::wstring text(count, 0);
    MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, value.data(), int(value.size()), text.data(), count);
    return text;
}

std::string utf8(const std::wstring& value) {
    if (value.empty()) return {};
    const auto count = WideCharToMultiByte(CP_UTF8, 0, value.data(), int(value.size()), nullptr, 0, nullptr, nullptr);
    std::string text(count, 0);
    WideCharToMultiByte(CP_UTF8, 0, value.data(), int(value.size()), text.data(), count, nullptr, nullptr);
    return text;
}

std::wstring environment(const wchar_t* key) {
    const auto size = GetEnvironmentVariableW(key, nullptr, 0);
    if (!size) return {};
    std::wstring value(size, 0);
    value.resize(GetEnvironmentVariableW(key, value.data(), size));
    return value;
}

fs::path executableDirectory() {
    std::wstring file(32768, 0);
    file.resize(GetModuleFileNameW(nullptr, file.data(), DWORD(file.size())));
    return fs::path(file).parent_path();
}

void observed(const std::wstring& line) {
    const auto output = environment(L"WOZAI_UI_PROBE_DIR");
    if (!output.empty()) {
        std::ofstream stream(fs::path(output) / L"observed.txt", std::ios::app | std::ios::binary);
        stream << utf8(line) << '\n';
    }
}

class Pipe {
public:
    ~Pipe() { if (handle) CloseHandle(handle); }
    Pipe(const Pipe&) = delete;
    Pipe& operator=(const Pipe&) = delete;
    Pipe() = default;
    HANDLE handle{};
};

class Room {
public:
    explicit Room(HWND receiver) : window(receiver) {}
    ~Room() { close(); }

    bool open() {
        if (process.handle) return true;
        GUID id{};
        if (FAILED(CoCreateGuid(&id))) return false;
        wchar_t token[40]{};
        StringFromGUID2(id, token, 40);
        std::error_code error;
        profile = fs::temp_directory_path(error) / (std::wstring(L"wozai-ui-lab-") + token);
        if (error) return false;
        const auto exe = executableDirectory() / L"core" / L"nearbyim.exe";
        auto args = L"\"" + exe.wstring() + L"\" --profile \"" + profile.wstring() +
                    L"\" --name \"Windows UI Lab\" nearby --bind 127.0.0.1:0 --no-discovery";
        const auto peer = environment(L"WOZAI_UI_PEER");
        if (peer.rfind(L"127.0.0.1:", 0) == 0 && peer.size() > 10 && peer.size() <= 15 &&
            peer.find_first_not_of(L"0123456789", 10) == std::wstring::npos) {
            args += L" --peer " + peer;
        }
        Pipe stdinRead, stdoutWrite;
        SECURITY_ATTRIBUTES inherit{sizeof(inherit), nullptr, TRUE};
        if (!CreatePipe(&stdinRead.handle, &input.handle, &inherit, 0) ||
            !CreatePipe(&output.handle, &stdoutWrite.handle, &inherit, 0)) return false;
        SetHandleInformation(input.handle, HANDLE_FLAG_INHERIT, 0);
        SetHandleInformation(output.handle, HANDLE_FLAG_INHERIT, 0);
        STARTUPINFOW startup{};
        startup.cb = sizeof(startup);
        startup.dwFlags = STARTF_USESTDHANDLES;
        startup.hStdInput = stdinRead.handle;
        startup.hStdOutput = startup.hStdError = stdoutWrite.handle;
        PROCESS_INFORMATION child{};
        if (!CreateProcessW(exe.c_str(), args.data(), nullptr, nullptr, TRUE, CREATE_NO_WINDOW,
                            nullptr, nullptr, &startup, &child)) return false;
        CloseHandle(child.hThread);
        process.handle = child.hProcess;
        reader = std::thread([this] {
            char buffer[8192];
            DWORD count{};
            std::string buffered;
            while (ReadFile(output.handle, buffer, sizeof(buffer), &count, nullptr) && count != 0) {
                buffered.append(buffer, count);
                for (auto end = buffered.find('\n'); end != std::string::npos; end = buffered.find('\n')) {
                    auto line = buffered.substr(0, end);
                    buffered.erase(0, end + 1);
                    if (!line.empty() && line.back() == '\r') line.pop_back();
                    auto text = std::make_unique<std::wstring>(fromUtf8(line));
                    if (PostMessageW(window, coreLine, 0, reinterpret_cast<LPARAM>(text.get()))) text.release();
                }
            }
        });
        return true;
    }

    bool send(const std::string& line) {
        DWORD used{};
        return input.handle && WriteFile(input.handle, line.data(), DWORD(line.size()), &used, nullptr) &&
               used == line.size();
    }

    void close() {
        if (!process.handle) return;
        send("/quit\n");
        if (WaitForSingleObject(process.handle, 1800) != WAIT_OBJECT_0) {
            TerminateProcess(process.handle, 1);
            WaitForSingleObject(process.handle, 1800);
        }
        if (reader.joinable()) reader.join();
        MSG queued{};
        while (PeekMessageW(&queued, window, coreLine, coreLine, PM_REMOVE))
            delete reinterpret_cast<std::wstring*>(queued.lParam);
        CloseHandle(process.handle);
        process.handle = nullptr;
        std::error_code error;
        fs::remove_all(profile, error);
    }

private:
    HWND window;
    Pipe process, input, output;
    std::thread reader;
    fs::path profile;
};

struct Message {
    std::wstring kind, time, body;
    float height() const { return kind == L"image" ? 128.f : 66.f; }
};

class Window {
public:
    explicit Window(HWND hwnd) : host(hwnd), room(hwnd) {
        D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, factory.GetAddressOf());
        DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
                            reinterpret_cast<IUnknown**>(writer.GetAddressOf()));
        CoCreateInstance(CLSID_WICImagingFactory, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(imaging.GetAddressOf()));
        auto image = executableDirectory() / L"assets" / L"wozai.png";
        ComPtr<IWICBitmapDecoder> decoder;
        if (imaging && SUCCEEDED(imaging->CreateDecoderFromFilename(image.c_str(), nullptr, GENERIC_READ,
                                    WICDecodeMetadataCacheOnDemand, decoder.GetAddressOf()))) {
            ComPtr<IWICBitmapFrameDecode> frame;
            if (SUCCEEDED(decoder->GetFrame(0, frame.GetAddressOf())) &&
                SUCCEEDED(imaging->CreateFormatConverter(bitmapSource.GetAddressOf()))) {
                if (FAILED(bitmapSource->Initialize(frame.Get(), GUID_WICPixelFormat32bppPBGRA,
                             WICBitmapDitherTypeNone, nullptr, 0, WICBitmapPaletteTypeMedianCut))) bitmapSource.Reset();
            }
        }
        std::ifstream scene(executableDirectory() / L"assets" / L"scene.txt", std::ios::binary);
        for (std::string row; std::getline(scene, row);) {
            if (!row.empty() && row.back() == '\r') row.pop_back();
            const auto p = row.find('\t');
            const auto q = row.find('\t', p + 1);
            if (p != std::string::npos && q != std::string::npos) {
                history.push_back({fromUtf8(row.substr(0, p)), fromUtf8(row.substr(p + 1, q - p - 1)), fromUtf8(row.substr(q + 1))});
            }
        }
        chats = control(L"BUTTON", L"聊天", chatsButton);
        nearby = control(L"BUTTON", L"附近", nearbyButton);
        attach = control(L"BUTTON", L"附件", attachButton);
        send = control(L"BUTTON", L"发送", sendButton);
        composer = control(L"EDIT", L"", 5, WS_BORDER | ES_AUTOHSCROLL);
        SendMessageW(composer, EM_SETCUEBANNER, FALSE, reinterpret_cast<LPARAM>(L"说点什么…"));
        SetWindowSubclasslessEdit();
    }

    ~Window() { if (font) DeleteObject(font); }

    void layout() {
        RECT area{};
        GetClientRect(host, &area);
        width = float(area.right);
        height = float(area.bottom);
        MoveWindow(chats, 20, 81, 94, 36, TRUE);
        MoveWindow(nearby, 127, 81, 94, 36, TRUE);
        MoveWindow(attach, 273, area.bottom - 52, 62, 35, TRUE);
        MoveWindow(composer, 348, area.bottom - 52, std::max(80L, area.right - 447), 35, TRUE);
        MoveWindow(send, area.right - 86, area.bottom - 52, 67, 35, TRUE);
        redrawControls = true;
        InvalidateRect(host, nullptr, FALSE);
    }

    void command(int id) {
        if (id == chatsButton || id == nearbyButton) {
            showingNearby = id == nearbyButton;
            scroll = 0;
            if (showingNearby && !room.open()) status = L"无法启动本地 Mesh";
            SetFocus(composer);
        } else if (id == sendButton) {
            const auto length = GetWindowTextLengthW(composer);
            if (!length) return;
            std::wstring body(length + 1, 0);
            GetWindowTextW(composer, body.data(), length + 1);
            body.resize(length);
            const auto encoded = utf8(body);
            if (showingNearby && (!ready || encoded.size() > 512 || encoded.front() == '/' || !room.send(encoded + "\n"))) return;
            (showingNearby ? live : history).push_back({L"outgoing", L"现在", std::move(body)});
            scroll = 0;
            SetWindowTextW(composer, L"");
        } else if (id == attachButton) {
            wchar_t file[MAX_PATH]{};
            OPENFILENAMEW open{};
            open.lStructSize = sizeof(open);
            open.hwndOwner = host;
            open.lpstrFile = file;
            open.nMaxFile = MAX_PATH;
            open.lpstrFilter = L"所有文件\0*.*\0";
            open.Flags = OFN_FILEMUSTEXIST | OFN_NOCHANGEDIR;
            if (GetOpenFileNameW(&open)) {
                (showingNearby ? live : history).push_back({L"outgoing", L"现在", fs::path(file).filename().wstring()});
                scroll = 0;
            }
        }
        InvalidateRect(host, nullptr, FALSE);
    }

    void line(const std::wstring& text) {
        if (text.rfind(L"Nearby · ", 0) == 0) {
            ready = true;
            status = L"本地回环 · 已加入";
            observed(L"ready");
        } else {
            const auto a = text.find(L"  "), b = text.find(L"  ", a + 2);
            if (a == std::wstring::npos || b == std::wstring::npos || !a ||
                text.substr(0, a).find_first_not_of(L"0123456789") != std::wstring::npos) return;
            auto body = text.substr(b + 2);
            live.push_back({L"incoming", text.substr(a + 2, b - a - 2), body});
            scroll = 0;
            observed(L"received|" + body);
        }
        InvalidateRect(host, nullptr, FALSE);
    }

    void wheel(int delta) {
        scroll = std::max(0.f, scroll + delta * .55f);
        InvalidateRect(host, nullptr, FALSE);
    }

    void paint() {
        PAINTSTRUCT paint{};
        const auto dc = BeginPaint(host, &paint);
        RECT client{};
        GetClientRect(host, &client);
        if (!target && factory) {
            // A render target bound to the paint DC honors the exclusion of native child controls.
            const auto properties = D2D1::RenderTargetProperties(D2D1_RENDER_TARGET_TYPE_DEFAULT,
                D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_IGNORE));
            if (SUCCEEDED(factory->CreateDCRenderTarget(&properties, target.GetAddressOf()))) {
                target->SetDpi(96, 96);
                target->CreateSolidColorBrush(D2D1::ColorF(ink), brush.GetAddressOf());
                if (bitmapSource) target->CreateBitmapFromWicBitmap(bitmapSource.Get(), bitmap.GetAddressOf());
            }
        }
        if (target && brush && SUCCEEDED(target->BindDC(dc, &client))) {
            target->BeginDraw();
            target->Clear(D2D1::ColorF(D2D1::ColorF::White));
            fill(0, 0, 245, height, sidebar);
            fill(245, 0, 246, height, 0xdfe3eb);
            text(L"我在", 20, 19, 210, 65, 28, ink, true);
            brush->SetColor(D2D1::ColorF(0xe5ebfa));
            target->FillRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(19, 141, 224, 204), 10, 10), brush.Get());
            text(L"林间 · 设计", 29, 150, 213, 176, 17, ink, true);
            text(L"下午到图书馆吗？", 29, 177, 213, 198, 14, muted);
            text(L"附近的设备", 29, 225, 213, 254, 16, ink);
            text(showingNearby ? L"附近" : L"林间 · 设计", 269, 16, width - 20, 48, 25, ink, true);
            text(showingNearby ? status : L"私聊 · 样例", 269, 53, width - 20, 74, 13, muted);
            fill(246, 80, width, 81, 0xe9ecf3);
            const auto& rows = showingNearby ? live : history;
            const auto bottom = height - 69;
            float total = 0;
            for (const auto& row : rows) total += row.height();
            scroll = std::min(scroll, std::max(0.f, total - (bottom - 90)));
            auto top = std::min(98.f, bottom - total) + scroll;
            target->PushAxisAlignedClip(D2D1::RectF(247, 82, width, bottom), D2D1_ANTIALIAS_MODE_PER_PRIMITIVE);
            for (const auto& row : rows) {
                const bool outgoing = row.kind == L"outgoing";
                const auto bubble = std::min(386.f, width - 299);
                const auto left = outgoing ? width - bubble - 20 : 271;
                const auto right = left + bubble;
                brush->SetColor(D2D1::ColorF(outgoing ? blue : grey));
                target->FillRoundedRectangle(D2D1::RoundedRect(D2D1::RectF(left, top, right, top + row.height() - 9), 13, 13), brush.Get());
                if (row.kind == L"image" && bitmap) {
                    target->DrawBitmap(bitmap.Get(), D2D1::RectF(left + 12, top + 10, left + 107, top + 105));
                    text(row.body, left + 121, top + 25, right - 9, top + 75, 15, ink);
                } else {
                    text(row.body, left + 12, top + 7, right - 11, top + 35, 16, ink);
                    text(row.time, left + 12, top + 34, right - 11, top + 56, 12, muted);
                }
                top += row.height();
            }
            target->PopAxisAlignedClip();
            fill(246, bottom, width, bottom + 1, 0xe9ecf3);
            if (target->EndDraw() == D2DERR_RECREATE_TARGET) { bitmap.Reset(); brush.Reset(); target.Reset(); }
        }
        EndPaint(host, &paint);
        if (redrawControls) {
            redrawControls = false;
            // Refresh controls after the first parent frame and after resizing, outside the paint DC.
            for (const auto item : {chats, nearby, attach, composer, send})
                RedrawWindow(item, nullptr, nullptr, RDW_INVALIDATE | RDW_ERASE | RDW_UPDATENOW);
        }
    }

    HWND composer{};
    WNDPROC editProc{};

private:
    HWND control(const wchar_t* kind, const wchar_t* label, int id, DWORD style = 0) {
        if (!font) font = CreateFontW(-16, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
                                      0, 0, CLEARTYPE_QUALITY, 0, L"Segoe UI");
        auto hwnd = CreateWindowW(kind, label, WS_CHILD | WS_VISIBLE | WS_TABSTOP | style,
                                  0, 0, 0, 0, host, reinterpret_cast<HMENU>(INT_PTR(id)), nullptr, nullptr);
        SendMessageW(hwnd, WM_SETFONT, reinterpret_cast<WPARAM>(font), TRUE);
        return hwnd;
    }

    void SetWindowSubclasslessEdit() {
        SetWindowLongPtrW(composer, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(this));
        editProc = reinterpret_cast<WNDPROC>(SetWindowLongPtrW(composer, GWLP_WNDPROC,
            reinterpret_cast<LONG_PTR>(+[](HWND hwnd, UINT event, WPARAM w, LPARAM l) -> LRESULT {
                auto window = reinterpret_cast<Window*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
                if (event == WM_KEYDOWN && w == VK_RETURN) { window->command(sendButton); return 0; }
                if (event == WM_CHAR && w == VK_RETURN) return 0;
                return CallWindowProcW(window->editProc, hwnd, event, w, l);
            })));
    }

    void fill(float left, float top, float right, float bottom, unsigned color) {
        brush->SetColor(D2D1::ColorF(color));
        target->FillRectangle(D2D1::RectF(left, top, right, bottom), brush.Get());
    }

    void text(const std::wstring& value, float left, float top, float right, float bottom,
              float size, unsigned color, bool strong = false) {
        if (!writer) return;
        ComPtr<IDWriteTextFormat> style;
        if (FAILED(writer->CreateTextFormat(L"Segoe UI", nullptr, strong ? DWRITE_FONT_WEIGHT_SEMI_BOLD : DWRITE_FONT_WEIGHT_NORMAL,
                                           DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL, size, L"zh-CN",
                                           style.GetAddressOf()))) return;
        brush->SetColor(D2D1::ColorF(color));
        target->DrawText(value.data(), UINT(value.size()), style.Get(), D2D1::RectF(left, top, right, bottom),
                         brush.Get(), D2D1_DRAW_TEXT_OPTIONS_CLIP);
    }

    HWND host, chats{}, nearby{}, attach{}, send{};
    HFONT font{};
    Room room;
    bool showingNearby{}, ready{}, redrawControls{true};
    float width{1000}, height{650}, scroll{};
    std::wstring status{L"正在启动 Mesh…"};
    std::vector<Message> history, live;
    ComPtr<ID2D1Factory> factory;
    ComPtr<IDWriteFactory> writer;
    ComPtr<IWICImagingFactory> imaging;
    ComPtr<IWICFormatConverter> bitmapSource;
    ComPtr<ID2D1DCRenderTarget> target;
    ComPtr<ID2D1SolidColorBrush> brush;
    ComPtr<ID2D1Bitmap> bitmap;
};

LRESULT CALLBACK dispatch(HWND hwnd, UINT event, WPARAM w, LPARAM l) {
    auto window = reinterpret_cast<Window*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    if (event == WM_CREATE) {
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(new Window(hwnd)));
        return 0;
    }
    if (window) {
        switch (event) {
        case WM_SIZE: window->layout(); return 0;
        case WM_PAINT: window->paint(); return 0;
        case WM_COMMAND: window->command(LOWORD(w)); return 0;
        case WM_MOUSEWHEEL: window->wheel(GET_WHEEL_DELTA_WPARAM(w)); return 0;
        case coreLine: {
            const std::unique_ptr<std::wstring> line(reinterpret_cast<std::wstring*>(l));
            window->line(*line);
            return 0;
        }
        case WM_GETMINMAXINFO: {
            auto info = reinterpret_cast<MINMAXINFO*>(l);
            info->ptMinTrackSize = {760, 500};
            return 0;
        }
        case WM_NCDESTROY:
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
            delete window;
            PostQuitMessage(0);
            break;
        }
    }
    return DefWindowProcW(hwnd, event, w, l);
}

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int show) {
    SetProcessDPIAware();
    INITCOMMONCONTROLSEX commonControls{sizeof(commonControls), ICC_STANDARD_CLASSES};
    InitCommonControlsEx(&commonControls);
    if (FAILED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED))) return 1;
    WNDCLASSW kind{};
    kind.hInstance = instance;
    kind.lpfnWndProc = dispatch;
    kind.lpszClassName = L"WozaiUiLab";
    kind.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    kind.hbrBackground = reinterpret_cast<HBRUSH>(COLOR_WINDOW + 1);
    if (!RegisterClassW(&kind)) { CoUninitialize(); return 2; }
    auto hwnd = CreateWindowW(kind.lpszClassName, L"我在 · Win32 / Direct2D", WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN,
                              CW_USEDEFAULT, CW_USEDEFAULT, 1080, 720, nullptr, nullptr, instance, nullptr);
    if (!hwnd) { CoUninitialize(); return 3; }
    ShowWindow(hwnd, show);
    const ACCEL shortcuts[] = {{FVIRTKEY | FCONTROL, '1', chatsButton}, {FVIRTKEY | FCONTROL, '2', nearbyButton}};
    const auto table = CreateAcceleratorTableW(const_cast<LPACCEL>(shortcuts), 2);
    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        if (!TranslateAcceleratorW(hwnd, table, &msg)) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
    DestroyAcceleratorTable(table);
    CoUninitialize();
    return int(msg.wParam);
}
