import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import QtQuick.Dialogs

ApplicationWindow {
    id: window
    visible: true
    width: 1080
    height: 720
    minimumWidth: 800
    minimumHeight: 525
    title: "我在 · Qt Quick"
    color: "white"

    function page(nearby) {
        roomLab.page(nearby)
        edit.forceActiveFocus()
    }

    function sendText() {
        if (roomLab.send(edit.text))
            edit.clear()
    }

    Shortcut { sequence: "Ctrl+1"; onActivated: window.page(false) }
    Shortcut { sequence: "Ctrl+2"; onActivated: window.page(true) }
    FileDialog {
        id: picker
        title: "选择一份文件"
        onAccepted: roomLab.attach(selectedFile)
    }

    RowLayout {
        anchors.fill: parent
        spacing: 0

        Rectangle {
            color: "#f3f5f9"
            Layout.preferredWidth: 242
            Layout.fillHeight: true

            ColumnLayout {
                anchors.fill: parent
                anchors.margins: 19
                spacing: 12

                Label { text: "我在"; color: "#17202f"; font.pixelSize: 29; font.weight: Font.DemiBold }
                RowLayout {
                    Layout.fillWidth: true
                    Button { text: "聊天"; Layout.fillWidth: true; Layout.preferredHeight: 36; onClicked: window.page(false) }
                    Button { text: "附近"; Layout.fillWidth: true; Layout.preferredHeight: 36; onClicked: window.page(true) }
                }
                Rectangle {
                    radius: 10; color: "#e5ebfa"
                    Layout.fillWidth: true; Layout.preferredHeight: 58; Layout.topMargin: 14
                    Label { anchors.centerIn: parent; text: "林间 · 设计\n下午到图书馆吗？"; color: "#17202f" }
                }
                Label { text: "附近的设备"; color: "#566274" }
                Item { Layout.fillHeight: true }
            }
        }

        ColumnLayout {
            Layout.fillWidth: true
            Layout.fillHeight: true
            Layout.margins: 18
            spacing: 8

            Label { text: roomLab.heading; color: "#17202f"; font.pixelSize: 24; font.weight: Font.DemiBold }
            Label { text: roomLab.status; color: "#566274" }
            ListView {
                id: history
                Layout.fillHeight: true
                Layout.fillWidth: true
                clip: true
                spacing: 8
                model: roomLab.messages
                onCountChanged: Qt.callLater(positionViewAtEnd)
                ScrollBar.vertical: ScrollBar {}
                delegate: Item {
                    id: row
                    required property var modelData
                    height: contents.implicitHeight + 18
                    width: history.width
                    Rectangle {
                        id: message
                        width: Math.min(385, row.width - 28)
                        height: row.height
                        x: row.modelData.kind === "outgoing" ? row.width - width - 10 : 0
                        radius: 12
                        color: row.modelData.kind === "outgoing" ? "#e1eafe" : "#f0f2f6"
                        ColumnLayout {
                            id: contents
                            anchors.left: parent.left
                            anchors.right: parent.right
                            anchors.top: parent.top
                            anchors.margins: 9
                            Image { visible: row.modelData.kind === "image"; source: roomLab.image; Layout.preferredWidth: 94; Layout.preferredHeight: 94 }
                            Label {
                                text: row.modelData.body; color: "#17202f"; font.pixelSize: 15
                                textFormat: Text.PlainText; wrapMode: Text.Wrap; Layout.fillWidth: true
                            }
                            Label { text: row.modelData.time; textFormat: Text.PlainText; color: "#566274"; font.pixelSize: 12 }
                        }
                    }
                }
            }
            RowLayout {
                Layout.fillWidth: true
                Button { text: "附件"; Layout.preferredWidth: 60; Layout.preferredHeight: 38; onClicked: picker.open() }
                TextField {
                    id: edit
                    placeholderText: "说点什么…"
                    Layout.fillWidth: true
                    Layout.preferredHeight: 38
                    verticalAlignment: TextInput.AlignVCenter
                    onAccepted: window.sendText()
                }
                Button { text: "发送"; Layout.preferredWidth: 60; Layout.preferredHeight: 38; highlighted: true; onClicked: window.sendText() }
            }
        }
    }
}
