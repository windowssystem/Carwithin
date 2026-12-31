import UIKit

/// In-app reader for full diagnostic log files persisted in Debug Mode, with direct system Share support.
final class DebugLogViewerController: UIViewController {
    private var files: [DiagnosticLogStore.LogFile] = []
    private var selectedFile: DiagnosticLogStore.LogFile?
    private var loadGeneration = UUID()

    private let headerBar = UIStackView()
    private let fileMenuButton = UIButton(type: .system)
    private let copyButton = UIButton(type: .system)
    private let noticeLabel = UILabel()
    private let textView = UITextView()
    private let emptyLabel = UILabel()
    private let spinner = UIActivityIndicatorView(style: .medium)
    private lazy var shareBarButton = UIBarButtonItem(
        image: UIImage(systemName: "square.and.arrow.up"),
        style: .plain,
        target: self,
        action: #selector(shareTapped)
    )

    override func viewDidLoad() {
        super.viewDidLoad()
        title = CWL("查看日志")
        view.backgroundColor = .systemGroupedBackground
        navigationItem.largeTitleDisplayMode = .never
        shareBarButton.accessibilityLabel = CWL("分享")
        navigationItem.rightBarButtonItem = shareBarButton

        var fileConfig = UIButton.Configuration.tinted()
        fileConfig.cornerStyle = .medium
        fileConfig.titleLineBreakMode = .byTruncatingMiddle
        fileMenuButton.configuration = fileConfig
        fileMenuButton.showsMenuAsPrimaryAction = true
        fileMenuButton.setContentHuggingPriority(.defaultLow, for: .horizontal)

        var copyConfig = UIButton.Configuration.tinted()
        copyConfig.image = UIImage(systemName: "doc.on.doc")
        copyConfig.cornerStyle = .medium
        copyButton.configuration = copyConfig
        copyButton.accessibilityLabel = CWL("复制日志")
        copyButton.addTarget(self, action: #selector(copyTapped), for: .touchUpInside)
        copyButton.setContentHuggingPriority(.required, for: .horizontal)

        headerBar.axis = .horizontal
        headerBar.spacing = 8
        headerBar.alignment = .center
        headerBar.addArrangedSubview(fileMenuButton)
        headerBar.addArrangedSubview(copyButton)
        headerBar.translatesAutoresizingMaskIntoConstraints = false

        noticeLabel.font = .preferredFont(forTextStyle: .footnote)
        noticeLabel.textColor = .secondaryLabel
        noticeLabel.numberOfLines = 0
        noticeLabel.isHidden = true
        noticeLabel.translatesAutoresizingMaskIntoConstraints = false

        textView.isEditable = false
        textView.font = .monospacedSystemFont(ofSize: 12, weight: .regular)
        textView.backgroundColor = .secondarySystemBackground
        textView.layer.cornerRadius = 12
        textView.layer.cornerCurve = .continuous
        textView.textContainerInset = UIEdgeInsets(top: 12, left: 10, bottom: 12, right: 10)
        textView.alwaysBounceVertical = true
        textView.translatesAutoresizingMaskIntoConstraints = false

        emptyLabel.text = CWL("暂无已存储的日志。\n开启「调试模式」可保留更多诊断日志。")
        emptyLabel.font = .preferredFont(forTextStyle: .subheadline)
        emptyLabel.textColor = .secondaryLabel
        emptyLabel.textAlignment = .center
        emptyLabel.numberOfLines = 0
        emptyLabel.isHidden = true
        emptyLabel.translatesAutoresizingMaskIntoConstraints = false

        spinner.hidesWhenStopped = true
        spinner.translatesAutoresizingMaskIntoConstraints = false

        let container = UIStackView(arrangedSubviews: [headerBar, noticeLabel, textView])
        container.axis = .vertical
        container.spacing = 10
        container.translatesAutoresizingMaskIntoConstraints = false

        view.addSubview(container)
        view.addSubview(emptyLabel)
        view.addSubview(spinner)

        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            container.topAnchor.constraint(equalTo: guide.topAnchor, constant: 12),
            container.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 16),
            container.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -16),
            container.bottomAnchor.constraint(equalTo: guide.bottomAnchor, constant: -12),
            emptyLabel.centerYAnchor.constraint(equalTo: guide.centerYAnchor),
            emptyLabel.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 32),
            emptyLabel.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -32),
            spinner.centerXAnchor.constraint(equalTo: textView.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: textView.centerYAnchor)
        ])
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        reloadFiles()
    }

    private func reloadFiles() {
        files = LocalDiagnosticLog.listFiles()
        if let current = selectedFile, let updated = files.first(where: { $0.url == current.url }) {
            selectedFile = updated
        } else {
            selectedFile = files.first
        }
        updateControls()
        loadSelectedFile()
    }

    private func updateControls() {
        let hasFiles = !files.isEmpty
        headerBar.isHidden = !hasFiles
        textView.isHidden = !hasFiles
        emptyLabel.isHidden = hasFiles
        shareBarButton.isEnabled = hasFiles
        copyButton.isEnabled = hasFiles
        if !hasFiles { noticeLabel.isHidden = true }

        guard let selectedFile else { return }
        let sizeText = DiagnosticLogStore.formatByteCount(selectedFile.sizeBytes)
        fileMenuButton.configuration?.title = "\(selectedFile.name) · \(sizeText)"
        fileMenuButton.configuration?.image = files.count > 1
            ? UIImage(systemName: "chevron.up.chevron.down",
                      withConfiguration: UIImage.SymbolConfiguration(textStyle: .footnote, scale: .small))
            : UIImage(systemName: "doc.text")
        fileMenuButton.configuration?.imagePlacement = files.count > 1 ? .trailing : .leading
        fileMenuButton.configuration?.imagePadding = 6

        if files.count > 1 {
            let actions = files.map { file in
                let detail = DiagnosticLogStore.formatByteCount(file.sizeBytes)
                return UIAction(
                    title: "\(file.name) (\(detail))",
                    state: file.url == selectedFile.url ? .on : .off
                ) { [weak self] _ in
                    self?.selectedFile = file
                    self?.updateControls()
                    self?.loadSelectedFile()
                }
            }
            fileMenuButton.menu = UIMenu(children: actions)
            fileMenuButton.isUserInteractionEnabled = true
        } else {
            fileMenuButton.menu = nil
            fileMenuButton.isUserInteractionEnabled = false
        }
    }

    private func loadSelectedFile() {
        guard let selectedFile else {
            textView.text = ""
            return
        }
        let generation = UUID()
        loadGeneration = generation
        spinner.startAnimating()
        LocalDiagnosticLog.readPreview(of: selectedFile.url) { [weak self] preview in
            guard let self, self.loadGeneration == generation else { return }
            self.spinner.stopAnimating()
            guard let preview else {
                self.noticeLabel.isHidden = true
                self.textView.text = CWL("无法读取日志文件。")
                return
            }
            if preview.isTruncated {
                self.noticeLabel.text = CWL("文件共 {1}，此处预览末尾内容。点按「分享」可导出此文件。", [
                    DiagnosticLogStore.formatByteCount(preview.totalBytes)
                ])
                self.noticeLabel.isHidden = false
            } else {
                self.noticeLabel.isHidden = true
            }
            self.textView.text = preview.text
            if !preview.text.isEmpty {
                let end = NSRange(location: max(0, self.textView.text.utf16.count - 1), length: 1)
                self.textView.scrollRangeToVisible(end)
            }
        }
    }

    @objc private func copyTapped() {
        UIPasteboard.general.string = LocalDiagnosticLog.environmentHeader + DiagnosticLogStore.redactCredentials(in: textView.text ?? "")
        let alert = UIAlertController(title: CWL("已复制"), message: CWL("日志已复制到剪贴板。"), preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: CWL("好"), style: .default))
        present(alert, animated: true)
    }

    @objc private func shareTapped() {
        guard let selectedFile else { return }
        if files.count <= 1 {
            shareExport(only: selectedFile.url)
            return
        }
        let sheet = UIAlertController(title: CWL("分享日志"), message: nil, preferredStyle: .actionSheet)
        sheet.addAction(UIAlertAction(title: CWL("分享当前文件（{1}）", [selectedFile.name]), style: .default) { [weak self] _ in
            self?.shareExport(only: selectedFile.url)
        })
        sheet.addAction(UIAlertAction(title: CWL("分享全部日志（{1} 个文件）", [String(files.count)]), style: .default) { [weak self] _ in
            self?.shareExport()
        })
        sheet.addAction(UIAlertAction(title: CWL("取消"), style: .cancel))
        sheet.popoverPresentationController?.barButtonItem = shareBarButton
        present(sheet, animated: true)
    }

    private func shareExport(only file: URL? = nil) {
        LocalDiagnosticLog.export(only: file) { [weak self] url in
            guard let self else { return }
            guard let url else {
                let warning = UIAlertController(title: CWL("无法读取日志文件。"), message: nil, preferredStyle: .alert)
                warning.addAction(UIAlertAction(title: CWL("好"), style: .default))
                self.present(warning, animated: true)
                return
            }
            self.presentShareSheet(for: url)
        }
    }

    private func presentShareSheet(for url: URL) {
        let activity = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        activity.popoverPresentationController?.barButtonItem = shareBarButton
        present(activity, animated: true)
    }
}
