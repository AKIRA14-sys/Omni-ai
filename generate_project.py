
#!/usr/bin/env python3
"""
Omni AI Stage 3.1
Adds Android phone-file and folder access to the existing Stage 3 project.
Uses Android Storage Access Framework; no unrestricted storage permission.
"""

from pathlib import Path
import shutil

ROOT = Path(__file__).resolve().parent
APP = ROOT / "generated_project"
JAVA = (
    APP / "app/src/main/java/com/aicodingagent/app/MainActivity.java"
)

IMPORTS = """
import android.provider.DocumentsContract;
"""

FIELDS = """
    private static final int PICK_PHONE_FILE = 502;
    private static final int PICK_PHONE_FOLDER = 503;
    private Uri grantedFolderUri = null;
"""

UI = r'''
        section("PHONE FILE ACCESS");

        page.addView(text(
            "Choose files or folders on your phone. "
            + "Omni AI only accesses locations you select.",
            12
        ));

        Button choosePhoneFile = button("Import a File From My Phone");
        page.addView(choosePhoneFile);
        choosePhoneFile.setOnClickListener(v -> choosePhoneFile());

        Button choosePhoneFolder = button("Grant Access to a Phone Folder");
        page.addView(choosePhoneFolder);
        choosePhoneFolder.setOnClickListener(v -> choosePhoneFolder());

        Button browsePhoneFolder = button("Browse Granted Phone Folder");
        page.addView(browsePhoneFolder);
        browsePhoneFolder.setOnClickListener(v -> browseGrantedFolder());

        TextView phoneFolderInfo = text(
            "Phone folder access is controlled by Android.",
            12
        );
        page.addView(phoneFolderInfo);
        updatePhoneFolderLabel(phoneFolderInfo);

'''

METHODS = r'''
    // ---------------------------------------------------------
    // Android phone-file access using Storage Access Framework
    // ---------------------------------------------------------

    private void choosePhoneFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        );
        startActivityForResult(intent, PICK_PHONE_FILE);
    }

    private void choosePhoneFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        );
        startActivityForResult(intent, PICK_PHONE_FOLDER);
    }

    private void updatePhoneFolderLabel(TextView label) {
        String saved = prefs.getString("phone_folder_uri", "");

        if (saved.isEmpty()) {
            label.setText("No phone folder has been selected.");
            return;
        }

        label.setText(
            "A phone folder has been selected. "
            + "You can browse it below."
        );
    }

    private void restorePhoneFolderPermission() {
        String saved = prefs.getString("phone_folder_uri", "");
        if (saved.isEmpty()) return;

        try {
            grantedFolderUri = Uri.parse(saved);
            getContentResolver().takePersistableUriPermission(
                grantedFolderUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            );
        } catch (Exception ignored) {
            grantedFolderUri = null;
        }
    }

    private void browseGrantedFolder() {
        String saved = prefs.getString("phone_folder_uri", "");

        if (saved.isEmpty()) {
            show("Choose a phone folder first.");
            return;
        }

        try {
            grantedFolderUri = Uri.parse(saved);
            browsePhoneFolder(grantedFolderUri, "Selected phone folder");
        } catch (Exception e) {
            show("Could not open the selected folder: " + safeError(e));
        }
    }

    private String getDocumentName(Uri uri) {
        Cursor cursor = null;

        try {
            cursor = getContentResolver().query(
                uri,
                new String[]{OpenableColumns.DISPLAY_NAME},
                null,
                null,
                null
            );

            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(
                    OpenableColumns.DISPLAY_NAME
                );

                if (index >= 0) return cursor.getString(index);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }

        return "imported-file.txt";
    }

    private String cleanDocumentName(String name) {
        if (name == null) name = "imported-file.txt";

        name = name.replace("/", "_")
            .replace("\\", "_")
            .replace("..", "_")
            .trim();

        if (name.isEmpty()) name = "imported-file.txt";
        if (name.length() > 100) name = name.substring(0, 100);

        return name;
    }

    private void importPhoneFile(Uri uri) {
        if (currentProject.isEmpty()) {
            show("Create or select a project before importing files.");
            return;
        }

        final String name = cleanDocumentName(getDocumentName(uri));

        new Thread(() -> {
            try {
                File folder = safeProjectPath("phone-imports");

                if (!folder.exists() && !folder.mkdirs()) {
                    throw new Exception("Could not create import folder.");
                }

                File destination = safeProjectPath("phone-imports/" + name);

                if (destination.exists()) {
                    throw new Exception(
                        "A file with that name already exists in phone-imports."
                    );
                }

                InputStream input = getContentResolver().openInputStream(uri);

                if (input == null) {
                    throw new Exception("Android could not open this file.");
                }

                long total = 0;

                try (InputStream in = input;
                     OutputStream out = new FileOutputStream(destination)) {

                    byte[] buffer = new byte[8192];
                    int count;

                    while ((count = in.read(buffer)) != -1) {
                        total += count;

                        if (total > MAX_FILE_SIZE) {
                            throw new Exception(
                                "Files larger than 1 MB cannot be imported "
                                + "into the current editor."
                            );
                        }

                        out.write(buffer, 0, count);
                    }
                }

                runOnUiThread(() -> {
                    refreshFileList();
                    openFile("phone-imports/" + name);
                    show("Phone file imported into your project.");
                });

            } catch (Exception e) {
                runOnUiThread(() ->
                    show("File import failed: " + safeError(e))
                );
            }
        }).start();
    }

    private void browsePhoneFolder(Uri folderUri, String folderName) {
        if (grantedFolderUri == null) {
            show("Grant access to a folder first.");
            return;
        }

        try {
            String documentId = DocumentsContract.getDocumentId(folderUri);

            Uri childrenUri =
                DocumentsContract.buildChildDocumentsUriUsingTree(
                    grantedFolderUri,
                    documentId
                );

            Cursor cursor = getContentResolver().query(
                childrenUri,
                new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                },
                null,
                null,
                null
            );

            if (cursor == null) {
                throw new Exception("Android could not list this folder.");
            }

            ArrayList<String> names = new ArrayList<>();
            ArrayList<Uri> uris = new ArrayList<>();
            ArrayList<Boolean> directories = new ArrayList<>();

            try {
                while (cursor.moveToNext()) {
                    String id = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);

                    boolean isDirectory =
                        DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);

                    names.add(
                        (isDirectory ? "📁 " : "📄 ")
                        + name
                    );

                    uris.add(
                        DocumentsContract.buildDocumentUriUsingTree(
                            grantedFolderUri,
                            id
                        )
                    );

                    directories.add(isDirectory);
                }
            } finally {
                cursor.close();
            }

            if (names.isEmpty()) {
                show("This folder is empty.");
                return;
            }

            String[] items = names.toArray(new String[0]);

            new AlertDialog.Builder(this)
                .setTitle(folderName)
                .setItems(items, (dialog, which) -> {
                    Uri selectedUri = uris.get(which);
                    String selectedName = names.get(which).substring(2);

                    if (directories.get(which)) {
                        browsePhoneFolder(
                            selectedUri,
                            folderName + " / " + selectedName
                        );
                    } else {
                        new AlertDialog.Builder(this)
                            .setTitle(selectedName)
                            .setMessage(
                                "Import this file into the current Omni AI project?"
                            )
                            .setPositiveButton("Import", (d, w) ->
                                importPhoneFile(selectedUri)
                            )
                            .setNegativeButton("Cancel", null)
                            .show();
                    }
                })
                .setNegativeButton("Close", null)
                .show();

        } catch (Exception e) {
            show("Folder browsing failed: " + safeError(e));
        }
    }

'''

def replace_once(source, old, new, description):
    count = source.count(old)

    if count != 1:
        raise RuntimeError(
            "Could not safely apply update: " + description
            + ". Expected one matching section, found "
            + str(count)
        )

    return source.replace(old, new, 1)


def main():
    if not JAVA.exists():
        raise RuntimeError(
            "The existing Stage 3 MainActivity.java was not found. "
            "Do not run this update on an empty generated_project folder."
        )

    source = JAVA.read_text(encoding="utf-8")

    if "OMNI_PHONE_ACCESS_STAGE_3_1" in source:
        print("Phone-file access update is already installed.")
        return

    source = replace_once(
        source,
        "import android.provider.OpenableColumns;",
        "import android.provider.OpenableColumns;\n"
        + IMPORTS.strip(),
        "Android document imports"
    )

    source = replace_once(
        source,
        "    private static final long MAX_FILE_SIZE = 1024 * 1024;",
        "    private static final long MAX_FILE_SIZE = 1024 * 1024;\n"
        + FIELDS.strip(),
        "phone access fields"
    )

    source = replace_once(
        source,
        '        page.addView(text("Files are stored in Omni AI\\'s private app storage.", 12));',
        '        page.addView(text("Files are stored in Omni AI\\'s private app storage.", 12));\n'
        + UI,
        "phone access controls"
    )

    source = replace_once(
        source,
        "    // ---------------------------------------------------------\n"
        "    // ZIP export using Android's document picker",
        METHODS
        + "    // ---------------------------------------------------------\n"
        "    // ZIP export using Android's document picker",
        "phone access methods"
    )

    source = replace_once(
        source,
        "    @Override protected void onActivityResult(\n"
        "        int requestCode, int resultCode, Intent data) {\n"
        "        super.onActivityResult(requestCode, resultCode, data);\n"
        "        if (requestCode != CREATE_ZIP || resultCode != RESULT_OK ||\n"
        "            data == null || data.getData() == null) return;\n\n"
        "        Uri uri = data.getData();",
        """    @Override protected void onActivityResult(
        int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (resultCode != RESULT_OK || data == null || data.getData() == null)
            return;

        Uri uri = data.getData();

        if (requestCode == PICK_PHONE_FILE) {
            int flags = data.getFlags()
                & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

            try {
                getContentResolver().takePersistableUriPermission(uri, flags);
            } catch (Exception ignored) {}

            importPhoneFile(uri);
            return;
        }

        if (requestCode == PICK_PHONE_FOLDER) {
            int flags = data.getFlags()
                & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

            try {
                getContentResolver().takePersistableUriPermission(uri, flags);
                grantedFolderUri = uri;

                prefs.edit()
                    .putString("phone_folder_uri", uri.toString())
                    .apply();

                show("Phone folder permission saved.");
            } catch (Exception e) {
                show("Could not save folder permission: " + safeError(e));
            }

            return;
        }

        if (requestCode != CREATE_ZIP) return;
""",
        "document picker result handling"
    )

    # Restore the saved folder permission when the app starts.
    source = replace_once(
        source,
        "        prefs = getSharedPreferences(PREF, MODE_PRIVATE);\n"
        "        ensureWorkspace();",
        "        prefs = getSharedPreferences(PREF, MODE_PRIVATE);\n"
        "        restorePhoneFolderPermission();\n"
        "        ensureWorkspace();",
        "restore folder permission"
    )

    # Bump the generated Android app version.
    gradle = APP / "app/build.gradle"

    if gradle.exists():
        gradle_text = gradle.read_text(encoding="utf-8")
        gradle_text = gradle_text.replace(
            "versionCode 3", "versionCode 4"
        ).replace(
            "versionName '1.2'", "versionName '1.3'"
        )
        gradle.write_text(gradle_text, encoding="utf-8")

    # Mark the updated source so the patch cannot be applied twice.
    source = source.replace(
        "public class MainActivity extends Activity {",
        "public class MainActivity extends Activity {\n"
        "    // OMNI_PHONE_ACCESS_STAGE_3_1",
        1
    )

    JAVA.write_text(source, encoding="utf-8")

    # Remove generated Gradle caches and build outputs from the repository.
    for folder in (
        APP / ".gradle",
        APP / "build",
        APP / "app/build"
    ):
        if folder.exists():
            shutil.rmtree(folder)

    (APP / ".gitignore").write_text(
        ".gradle/\n"
        "build/\n"
        "*/build/\n"
        "local.properties\n"
        "*.iml\n",
        encoding="utf-8"
    )

    print("Omni AI Stage 3.1 phone-file access update completed.")
    print("Android file picker: added.")
    print("Android folder picker: added.")
    print("Persistent folder permission: added.")
    print("Phone file import: added.")
    print("Gradle cache cleanup: completed.")


if __name__ == "__main__":
    main()
