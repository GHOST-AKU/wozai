#include <QCoreApplication>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QProcess>
#include <QRegularExpression>
#include <QStringList>
#include <QUuid>
#include <QVariantList>

#ifdef LAB_QUICK
#include <QGuiApplication>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#else
#include <QApplication>
#include <QFileDialog>
#include <QFrame>
#include <QHBoxLayout>
#include <QKeySequence>
#include <QLabel>
#include <QLineEdit>
#include <QPixmap>
#include <QPushButton>
#include <QScrollArea>
#include <QScrollBar>
#include <QShortcut>
#include <QVBoxLayout>
#include <QWidget>
#endif

class Room : public QObject {
    Q_OBJECT
    Q_PROPERTY(QVariantList messages READ messages NOTIFY changed)
    Q_PROPERTY(QString heading READ heading NOTIFY changed)
    Q_PROPERTY(QString status READ status NOTIFY changed)
    Q_PROPERTY(QUrl image READ image CONSTANT)

public:
    Room() {
        QFile scene(asset("scene.txt"));
        if (scene.open(QIODevice::ReadOnly)) {
            while (!scene.atEnd()) {
                const auto fields = QString::fromUtf8(scene.readLine()).trimmed().split('\t');
                if (fields.size() == 3) chat.append(row(fields[0], fields[1], fields[2]));
            }
        }
        connect(&core, &QProcess::readyReadStandardOutput, this, [this] {
            while (core.canReadLine()) {
                const auto line = QString::fromUtf8(core.readLine()).trimmed();
                if (line.startsWith("Nearby · ")) {
                    ready = true;
                    changed();
                    observed("ready");
                    continue;
                }
                static const QRegularExpression received(R"(^[0-9]+  (.+?)  (.*)$)");
                const auto found = received.match(line);
                if (found.hasMatch()) {
                    live.append(row("incoming", found.captured(1), found.captured(2)));
                    changed();
                    observed("received|" + found.captured(2));
                }
            }
        });
        connect(&core, &QProcess::errorOccurred, this, [this](auto error) {
            if (error == QProcess::FailedToStart) { failed = true; changed(); }
        });
        core.setCreateProcessArgumentsModifier([](QProcess::CreateProcessArguments* args) {
            args->flags |= 0x08000000; // CREATE_NO_WINDOW
        });
        core.setProcessChannelMode(QProcess::MergedChannels);
    }

    ~Room() override {
        if (core.state() != QProcess::NotRunning) {
            core.write("/quit\n");
            core.closeWriteChannel();
            if (!core.waitForFinished(1800)) { core.kill(); core.waitForFinished(1800); }
        }
        if (!profile.isEmpty()) QDir(profile).removeRecursively();
    }

    QString asset(const QString& name) const { return QCoreApplication::applicationDirPath() + "/assets/" + name; }
    QUrl image() const { return QUrl::fromLocalFile(asset("wozai.png")); }
    QVariantList messages() const { return nearby ? live : chat; }
    QString heading() const { return nearby ? QStringLiteral("附近") : QStringLiteral("林间 · 设计"); }
    QString status() const {
        if (!nearby) return QStringLiteral("私聊 · 样例");
        if (failed) return QStringLiteral("无法启动本地 Mesh");
        return ready ? QStringLiteral("本地回环 · 已加入") : QStringLiteral("正在启动本地 Mesh…");
    }

    Q_INVOKABLE void page(bool showNearby) {
        nearby = showNearby;
        if (nearby && profile.isEmpty()) {
            profile = QDir::temp().filePath("wozai-ui-lab-" + QUuid::createUuid().toString(QUuid::WithoutBraces));
            QStringList arguments = {"--profile", profile, "--name", "Windows UI Lab",
                                     "nearby", "--bind", "127.0.0.1:0", "--no-discovery"};
            const auto peer = qEnvironmentVariable("WOZAI_UI_PEER");
            static const QRegularExpression loopback(R"(^127\.0\.0\.1:[1-9][0-9]{0,4}$)");
            if (loopback.match(peer).hasMatch()) arguments << "--peer" << peer;
            core.start(QCoreApplication::applicationDirPath() + "/core/nearbyim.exe", arguments);
        }
        changed();
    }

    Q_INVOKABLE bool send(QString text) {
        text = text.trimmed();
        const auto utf8 = text.toUtf8();
        if (text.isEmpty() || text.startsWith('/') || text.contains('\n') || text.contains('\r') || utf8.size() > 512)
            return false;
        if (nearby && (!ready || core.state() != QProcess::Running || core.write(utf8 + "\n") < 0)) return false;
        (nearby ? live : chat).append(row("outgoing", QStringLiteral("现在"), text));
        changed();
        return true;
    }

    Q_INVOKABLE void attach(const QUrl& file) {
        if (!file.isLocalFile()) return;
        (nearby ? live : chat).append(row("outgoing", QStringLiteral("附件样例"), QFileInfo(file.toLocalFile()).fileName()));
        changed();
    }

signals:
    void changed();

private:
    static QVariantMap row(const QString& kind, const QString& time, const QString& body) {
        return {{"kind", kind}, {"time", time}, {"body", body}};
    }
    static void observed(const QString& line) {
        const auto directory = qEnvironmentVariable("WOZAI_UI_PROBE_DIR");
        if (directory.isEmpty()) return;
        QFile file(QDir(directory).filePath("observed.txt"));
        if (file.open(QIODevice::Append)) file.write(line.toUtf8() + "\n");
    }

    QProcess core;
    QString profile;
    QVariantList chat, live;
    bool nearby{}, ready{}, failed{};
};

#ifndef LAB_QUICK
void widgets(Room& room, QWidget& window) {
    window.setWindowTitle(QStringLiteral("我在 · Qt Widgets"));
    window.setMinimumSize(800, 525);
    window.resize(1080, 720);
    window.setStyleSheet("QWidget { color:#17202f; font: 14px 'Segoe UI'; }"
                         "QWidget#host { background:white; } QWidget#sidebar{background:#f3f5f9;}"
                         "QPushButton { border:0; border-radius:8px; background:#edf0f5; padding:8px 14px; }"
                         "QPushButton:hover { background:#e0e8fb; }"
                         "QPushButton#send { background:#244fd1; color:white; }"
                         "QLineEdit { padding:9px 12px; border:1px solid #dbe0e8; border-radius:9px; }");
    window.setObjectName("host");
    auto root = new QHBoxLayout(&window);
    root->setContentsMargins(0, 0, 0, 0);
    auto side = new QWidget;
    side->setObjectName("sidebar");
    side->setFixedWidth(242);
    auto left = new QVBoxLayout(side);
    left->setContentsMargins(19, 20, 19, 20);
    auto brand = new QLabel(QStringLiteral("我在"));
    brand->setStyleSheet("font-size:29px; font-weight:600;");
    left->addWidget(brand);
    auto nav = new QHBoxLayout;
    auto chat = new QPushButton(QStringLiteral("聊天"));
    auto nearby = new QPushButton(QStringLiteral("附近"));
    nav->addWidget(chat);
    nav->addWidget(nearby);
    left->addLayout(nav);
    auto contact = new QLabel(QStringLiteral("林间 · 设计\n下午到图书馆吗？"));
    contact->setStyleSheet("background:#e5ebfa; border-radius:10px; padding:11px;");
    left->addSpacing(20);
    left->addWidget(contact);
    left->addSpacing(8);
    left->addWidget(new QLabel(QStringLiteral("附近的设备")));
    left->addStretch();
    root->addWidget(side);

    auto column = new QVBoxLayout;
    column->setContentsMargins(18, 15, 18, 15);
    root->addLayout(column, 1);
    auto heading = new QLabel, status = new QLabel;
    heading->setStyleSheet("font-size:22px; font-weight:600;");
    status->setStyleSheet("color:#566274;");
    column->addWidget(heading);
    column->addWidget(status);
    auto scroll = new QScrollArea;
    scroll->setWidgetResizable(true);
    scroll->setFrameShape(QFrame::NoFrame);
    scroll->setStyleSheet("QScrollArea{background:white;}");
    column->addWidget(scroll, 1);
    auto entry = new QHBoxLayout;
    auto composer = new QLineEdit;
    composer->setPlaceholderText(QStringLiteral("说点什么…"));
    auto attachment = new QPushButton(QStringLiteral("附件"));
    auto send = new QPushButton(QStringLiteral("发送"));
    send->setObjectName("send");
    entry->addWidget(attachment);
    entry->addWidget(composer, 1);
    entry->addWidget(send);
    column->addLayout(entry);

    auto refresh = [=, &room] {
        heading->setText(room.heading());
        status->setText(room.status());
        auto history = new QWidget;
        history->setStyleSheet("background:white;");
        auto rows = new QVBoxLayout(history);
        rows->setContentsMargins(0, 10, 0, 10);
        rows->setSpacing(9);
        for (const auto& item : room.messages()) {
            const auto row = item.toMap();
            auto bubble = new QFrame;
            auto contents = new QVBoxLayout(bubble);
            contents->setContentsMargins(12, 8, 12, 8);
            const bool outgoing = row["kind"] == "outgoing";
            bubble->setStyleSheet(outgoing ? "QFrame { background:#e1eafe; border-radius:11px; }"
                                          : "QFrame { background:#f0f2f6; border-radius:11px; }");
            if (row["kind"] == "image") {
                auto preview = new QLabel;
                preview->setPixmap(QPixmap(room.asset("wozai.png")).scaled(92, 92, Qt::KeepAspectRatio, Qt::SmoothTransformation));
                contents->addWidget(preview);
            }
            auto text = new QLabel(row["body"].toString());
            text->setTextFormat(Qt::PlainText);
            text->setWordWrap(true);
            const auto textWidth = text->fontMetrics().horizontalAdvance(text->text());
            const auto estimate = row["kind"] == "image" ? 168 : qBound(123, textWidth + 34, 385);
            bubble->setFixedWidth(estimate);
            text->setMinimumHeight(text->heightForWidth(estimate - 24));
            contents->addWidget(text);
            auto time = new QLabel(row["time"].toString());
            time->setTextFormat(Qt::PlainText);
            time->setStyleSheet("font-size:12px; color:#566274;");
            contents->addWidget(time);
            rows->addWidget(bubble, 0, outgoing ? Qt::AlignRight : Qt::AlignLeft);
        }
        rows->addStretch();
        scroll->setWidget(history);
        scroll->verticalScrollBar()->setValue(scroll->verticalScrollBar()->maximum());
    };
    QObject::connect(&room, &Room::changed, &window, refresh);
    auto page = [=, &room](bool active) { room.page(active); composer->setFocus(); };
    QObject::connect(chat, &QPushButton::clicked, &window, [=]{ page(false); });
    QObject::connect(nearby, &QPushButton::clicked, &window, [=]{ page(true); });
    auto chatShortcut = new QShortcut(QKeySequence("Ctrl+1"), &window);
    auto nearbyShortcut = new QShortcut(QKeySequence("Ctrl+2"), &window);
    QObject::connect(chatShortcut, &QShortcut::activated, &window, [=]{ page(false); });
    QObject::connect(nearbyShortcut, &QShortcut::activated, &window, [=]{ page(true); });
    auto sendText = [=, &room] { if (room.send(composer->text())) composer->clear(); };
    QObject::connect(send, &QPushButton::clicked, &window, sendText);
    QObject::connect(composer, &QLineEdit::returnPressed, &window, sendText);
    QObject::connect(attachment, &QPushButton::clicked, &window, [&, composer] {
        const auto selected = QFileDialog::getOpenFileName(&window, QStringLiteral("选择一份文件"));
        if (!selected.isEmpty()) room.attach(QUrl::fromLocalFile(selected));
        composer->setFocus();
    });
    refresh();
}
#endif

int main(int argc, char* argv[]) {
#ifdef LAB_QUICK
    QGuiApplication app(argc, argv);
    Room room;
    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty("roomLab", &room);
    engine.load(QUrl(QStringLiteral("qrc:/qml/Main.qml")));
    if (engine.rootObjects().isEmpty()) return 1;
#else
    QApplication app(argc, argv);
    Room room;
    QWidget window;
    widgets(room, window);
    window.show();
#endif
    return app.exec();
}

#include "main.moc"
