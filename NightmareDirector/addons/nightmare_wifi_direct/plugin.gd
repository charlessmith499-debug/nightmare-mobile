@tool
extends EditorPlugin

var export_plugin: EditorExportPlugin

func _enter_tree() -> void:
    export_plugin = WifiDirectExport.new()
    add_export_plugin(export_plugin)

func _exit_tree() -> void:
    if export_plugin != null:
        remove_export_plugin(export_plugin)
        export_plugin = null

class WifiDirectExport extends EditorExportPlugin:
    func _get_name() -> String:
        return "NightmareWifiDirect"

    func _supports_platform(platform: EditorExportPlatform) -> bool:
        return platform.get_os_name() == "Android"

    func _get_android_dependencies(platform: EditorExportPlatform, debug: bool) -> PackedStringArray:
        # The thin plugin AAR does not embed its Maven dependencies.
        return PackedStringArray(["com.microsoft.onnxruntime:onnxruntime-android:1.29.0","com.google.mlkit:face-detection:16.1.7"])

    func _get_android_libraries(platform: EditorExportPlatform, debug: bool) -> PackedStringArray:
        var aar := "res://addons/nightmare_wifi_direct/bin/NightmareWifiDirect.aar"
        if FileAccess.file_exists(aar):
            return PackedStringArray([aar])
        push_error("Nightmare Wi-Fi Direct AAR missing. Compile native plugin before Android export.")
        return PackedStringArray()
