
#!/usr/bin/env python3
"""
Omni AI Android project generator.

Creates a complete, buildable Android starter project in generated_project.
The NVIDIA API key is deliberately NOT embedded in the APK.
"""

from pathlib import Path
import textwrap

ROOT = Path(__file__).resolve().parent / "generated_project"

FILES = {
    "settings.gradle": """
        pluginManagement {
            repositories {
                google()
                mavenCentral()
                gradlePluginPortal()
            }
        }

        dependencyResolutionManagement {
            repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
            repositories {
                google()
                mavenCentral()
            }
        }

        rootProject.name = "OmniAI"
        include(":app")
    """,

    "build.gradle": """
        plugins {
            id 'com.android.application' version '8.5.2' apply false
        }
    """,

    "gradle.properties": """
        org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
        android.useAndroidX=true
    """,

    "app/build.gradle": """
        plugins {
            id 'com.android.application'
        }

        android {
            namespace 'com.aicodingagent.app'
            compileSdk 34

            defaultConfig {
                applicationId 'com.aicodingagent.app'
                minSdk 23
                targetSdk 34
                versionCode 1
                versionName '1.0'
            }
        }
    """,

    "app/src/main/AndroidManifest.xml": """
        <manifest xmlns:android="http://schemas.android.com/apk/res/android">
            <application
                android:theme="@android:style/Theme.Material.NoActionBar"
                android:label="Omni AI"
                android:usesCleartextTraffic="false">
                <activity
                    android:name=".MainActivity"
                    android:exported="true">
                    <intent-filter>
                        <action android:name="android.intent.action.MAIN"/>
                        <category android:name="android.intent.category.LAUNCHER"/>
                    </intent-filter>
                </activity>
            </application>
        </manifest>
    """,

    "app/src/main/java/com/aicodingagent/app/MainActivity.java": """
        package com.aicodingagent.app;

        import android.app.Activity;
        import android.os.Bundle;
        import android.graphics.Color;
        import android.view.Gravity;
        import android.widget.LinearLayout;
        import android.widget.TextView;
        import android.widget.EditText;
        import android.widget.Button;

        public class MainActivity extends Activity {

            @Override
            protected void onCreate(Bundle savedInstanceState) {
                super.onCreate(savedInstanceState);

                LinearLayout layout = new LinearLayout(this);
                layout.setOrientation(LinearLayout.VERTICAL);
                layout.setGravity(Gravity.CENTER);
                layout.setPadding(32, 32, 32, 32);
                layout.setBackgroundColor(Color.rgb(10, 16, 30));

                TextView title = new TextView(this);
                title.setText("OMNI AI");
                title.setTextSize(32);
                title.setTextColor(Color.WHITE);
                title.setGravity(Gravity.CENTER);

                TextView subtitle = new TextView(this);
                subtitle.setText("Your AI workspace");
                subtitle.setTextSize(16);
                subtitle.setTextColor(Color.LTGRAY);
                subtitle.setGravity(Gravity.CENTER);

                EditText prompt = new EditText(this);
                prompt.setHint("Ask Omni AI...");
                prompt.setTextColor(Color.WHITE);
                prompt.setHintTextColor(Color.LTGRAY);

                Button send = new Button(this);
                send.setText("Send");

                TextView response = new TextView(this);
                response.setText(
                    "Omni AI starter is ready. Connect a secure AI backend to enable responses."
                );
                response.setTextColor(Color.WHITE);
                response.setTextSize(16);

                send.setOnClickListener(v -> {
                    response.setText(
                        "Your message: " + prompt.getText().toString()
                        + "\\n\\nAI service is not connected yet."
                    );
                });

                layout.addView(title);
                layout.addView(subtitle);
                layout.addView(prompt);
                layout.addView(send);
                layout.addView(response);

                setContentView(layout);
            }
        }
    """
}


def write_file(relative_path, content):
    path = ROOT / relative_path
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        textwrap.dedent(content).strip() + "\n",
        encoding="utf-8"
    )


def main():
    ROOT.mkdir(parents=True, exist_ok=True)

    for relative_path, content in FILES.items():
        write_file(relative_path, content)

    print("Omni AI Android starter project generated.")
    print(f"Project location: {ROOT}")


if __name__ == "__main__":
    main()
