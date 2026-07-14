package com.musicdecode.android;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.method.ScrollingMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MainActivity extends Activity {
    private static final int REQUEST_NCM_FILES = 1001;
    private static final int REQUEST_OUTPUT_DIR = 1002;
    private static final int REQUEST_NCM_DIRECTORY = 1003;

    private final List<Uri> selectedFiles = new ArrayList<>();
    private Uri outputTreeUri;
    private String inputSummary = "";

    private TextView statusText;
    private TextView fileSummaryText;
    private TextView outputSummaryText;
    private EditText threadEditText;
    private Button convertButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(createContentView());
        refreshState();
    }

    private View createContentView() {
        ScrollView scrollView = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(20));
        scrollView.addView(root);

        TextView title = new TextView(this);
        title.setText("music_decode");
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(title, matchWrap());

        TextView subtitle = new TextView(this);
        subtitle.setText("自动识别 NCM / QMC / KGM / VPR 并一键解码");
        subtitle.setTextSize(15);
        subtitle.setGravity(Gravity.CENTER_HORIZONTAL);
        subtitle.setPadding(0, dp(6), 0, dp(20));
        root.addView(subtitle, matchWrap());

        Button chooseFilesButton = new Button(this);
        chooseFilesButton.setText("选择加密音乐文件");
        chooseFilesButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                chooseFiles();
            }
        });
        root.addView(chooseFilesButton, matchWrap());

        Button chooseFolderButton = new Button(this);
        chooseFolderButton.setText("一键扫描文件夹");
        chooseFolderButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                chooseInputDirectory();
            }
        });
        root.addView(chooseFolderButton, matchWrap());

        fileSummaryText = new TextView(this);
        fileSummaryText.setPadding(0, dp(8), 0, dp(14));
        root.addView(fileSummaryText, matchWrap());

        Button chooseOutputButton = new Button(this);
        chooseOutputButton.setText("选择输出目录");
        chooseOutputButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                chooseOutputDirectory();
            }
        });
        root.addView(chooseOutputButton, matchWrap());

        outputSummaryText = new TextView(this);
        outputSummaryText.setPadding(0, dp(8), 0, dp(14));
        root.addView(outputSummaryText, matchWrap());

        threadEditText = new EditText(this);
        threadEditText.setHint("线程数，留空自动");
        threadEditText.setSingleLine(true);
        threadEditText.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        root.addView(threadEditText, matchWrap());

        convertButton = new Button(this);
        convertButton.setText("开始转换");
        convertButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                startConvert();
            }
        });
        root.addView(convertButton, matchWrap());

        statusText = new TextView(this);
        statusText.setTextSize(13);
        statusText.setPadding(0, dp(16), 0, 0);
        statusText.setMinLines(10);
        statusText.setMovementMethod(new ScrollingMovementMethod());
        root.addView(statusText, matchWrap());

        return scrollView;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void chooseFiles() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_NCM_FILES);
    }

    private void chooseInputDirectory() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_NCM_DIRECTORY);
    }

    private void chooseOutputDirectory() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_OUTPUT_DIR);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }

        if (requestCode == REQUEST_NCM_FILES) {
            selectedFiles.clear();
            ClipData clipData = data.getClipData();
            if (clipData != null) {
                for (int i = 0; i < clipData.getItemCount(); i++) {
                    Uri uri = clipData.getItemAt(i).getUri();
                    takeReadPermission(uri);
                    selectedFiles.add(uri);
                }
            } else if (data.getData() != null) {
                Uri uri = data.getData();
                takeReadPermission(uri);
                selectedFiles.add(uri);
            }
            inputSummary = "已选择 " + selectedFiles.size() + " 个文件";
            appendLog(inputSummary);
        } else if (requestCode == REQUEST_OUTPUT_DIR) {
            outputTreeUri = data.getData();
            takeTreePermission(outputTreeUri);
            appendLog("已选择输出目录。");
        } else if (requestCode == REQUEST_NCM_DIRECTORY) {
            Uri inputTreeUri = data.getData();
            takeReadTreePermission(inputTreeUri);
            selectedFiles.clear();
            collectSupportedFilesFromTree(inputTreeUri, selectedFiles);
            inputSummary = "已从文件夹找到 " + selectedFiles.size() + " 个支持文件";
            appendLog(inputSummary);
        }
        refreshState();
    }

    private void takeReadPermission(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
    }

    private void takeTreePermission(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            );
        } catch (Exception ignored) {
        }
    }

    private void takeReadTreePermission(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
    }

    private void collectSupportedFilesFromTree(Uri treeUri, List<Uri> output) {
        if (treeUri == null) {
            return;
        }

        try {
            String rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri);
            collectSupportedFilesFromDocument(treeUri, rootDocumentId, output);
        } catch (Exception error) {
            appendLog("[失败] 扫描文件夹失败：" + error.getMessage());
        }
    }

    private void collectSupportedFilesFromDocument(Uri treeUri, String documentId, List<Uri> output) {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId);
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(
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
                return;
            }

            while (cursor.moveToNext()) {
                String childDocumentId = cursor.getString(0);
                String displayName = cursor.getString(1);
                String mimeType = cursor.getString(2);

                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mimeType)) {
                    collectSupportedFilesFromDocument(treeUri, childDocumentId, output);
                    continue;
                }

                Uri childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocumentId);
                if (AudioConverter.isCandidateFileName(displayName)
                        && AudioConverter.isSupportedUri(this, childUri, displayName)) {
                    output.add(childUri);
                }
            }
        } catch (Exception error) {
            appendLog("[提示] 跳过无法读取的目录：" + error.getMessage());
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private void refreshState() {
        fileSummaryText.setText(selectedFiles.isEmpty()
                ? "还没有选择加密音乐文件或文件夹"
                : inputSummary);
        outputSummaryText.setText(outputTreeUri == null ? "还没有选择输出目录" : "输出目录已选择");
        convertButton.setEnabled(!selectedFiles.isEmpty() && outputTreeUri != null);
    }

    private void startConvert() {
        if (selectedFiles.isEmpty() || outputTreeUri == null) {
            appendLog("请先选择加密音乐文件和输出目录。");
            return;
        }

        convertButton.setEnabled(false);
        final int total = selectedFiles.size();
        final int threadCount = Math.min(resolveThreadCount(), total);
        final AtomicInteger next = new AtomicInteger(0);
        final AtomicInteger success = new AtomicInteger(0);
        final AtomicInteger failed = new AtomicInteger(0);

        appendLog("开始转换，线程数：" + threadCount);
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        for (int i = 0; i < threadCount; i++) {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        int index = next.getAndIncrement();
                        if (index >= total) {
                            break;
                        }

                        Uri inputUri = selectedFiles.get(index);
                        try {
                            AudioConverter.Result result =
                                    AudioConverter.convert(MainActivity.this, inputUri, outputTreeUri);
                            success.incrementAndGet();
                            appendLog("[完成] [" + result.formatName + "] " + result.outputName);
                        } catch (Exception error) {
                            failed.incrementAndGet();
                            appendLog("[失败] " + NcmConverter.getDisplayName(MainActivity.this, inputUri) + "：" + error.getMessage());
                        }
                    }
                }
            });
        }

        executor.shutdown();
        new Thread(new Runnable() {
            @Override
            public void run() {
                while (!executor.isTerminated()) {
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        appendLog("转换完成。成功：" + success.get() + "，失败：" + failed.get());
                        convertButton.setEnabled(true);
                    }
                });
            }
        }).start();
    }

    private int resolveThreadCount() {
        String text = threadEditText.getText().toString().trim();
        if (text.isEmpty()) {
            return Math.max(1, Runtime.getRuntime().availableProcessors());
        }

        try {
            return Math.max(1, Integer.parseInt(text));
        } catch (NumberFormatException ignored) {
            return Math.max(1, Runtime.getRuntime().availableProcessors());
        }
    }

    private void appendLog(String line) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                statusText.append(line + "\n");
                int scrollAmount = statusText.getLayout() == null
                        ? 0
                        : statusText.getLayout().getLineTop(statusText.getLineCount()) - statusText.getHeight();
                if (scrollAmount > 0) {
                    statusText.scrollTo(0, scrollAmount);
                }
            }
        });
    }
}
