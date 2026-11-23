"""Disassemble one APK using baksmali bundled with Android cmdline-tools."""
import subprocess


def disassemble(apk, destination, classpath):
    subprocess.run(['java', '-Xmx320m', '-cp', str(classpath), 'com.android.tools.smali.baksmali.Main',
                    'disassemble', '-j', '1', '-o', str(destination), str(apk)], check=True)
    return destination / 'org/vibeorg/yaps'
