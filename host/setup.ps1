$ErrorActionPreference="Stop"
[Console]::OutputEncoding=New-Object System.Text.UTF8Encoding($false)
Add-Type -AssemblyName System.Windows.Forms
[System.Windows.Forms.Application]::EnableVisualStyles()
function Confirm([string]$content) {
  return [Windows.Forms.MessageBox]::Show($content,'爱丽丝在看着你 · Windows 网关','YesNo','Question','Button2') -eq 'Yes'
}
$items=@()
do{
  $picker=New-Object Windows.Forms.FolderBrowserDialog
  $picker.Description='选择要在手机上查看的项目文件夹。查看文件和差异时，请选择 Git 仓库根目录。'
  $picker.ShowNewFolderButton=$false
  if($picker.ShowDialog() -ne 'OK'){break}
  $root=$picker.SelectedPath
  $logs=@()
  if(Confirm '为这个项目添加会话？请选择允许展示的 Codex、Antigravity 或 DSH 会话文件，取消则跳过。'){
    do{
      $f=New-Object Windows.Forms.OpenFileDialog
      $f.Filter='Agent logs (*.jsonl;*.jsonl.zstd)|*.jsonl;*.jsonl.zstd'
      $f.Multiselect=$true
      $f.Title='选择指定会话文件，不会自动扫描其他聊天'
      if($f.ShowDialog() -ne 'OK'){break}
      $logs+=@($f.FileNames)
    }while(Confirm '继续从其他目录添加会话？')
  }
  $review=Confirm '允许配对手机在此项目发起新的 Codex CLI 只读提问？使用电脑上已配置的 Codex 账号及额度，可能向其模型服务传输项目上下文。默认不开启。不接管原会话。'
  $mode='';$ag=$false;$art=$false
  if($logs.Count -gt 0){
    if(Confirm '允许在当前账号可见且项目匹配的 Codex 原线程中发起新一轮只读分析？这会写入原对话且使用账号额度；不要在电脑上同时运行同一线程。'){$mode='read-only'}
    $ag=Confirm '启用 Antigravity 待发队列？需你另行在本项目安装 PreInvocation 扩展。仅配对手机可排队，下一次调用时交付。'
    $art=Confirm '允许读取所选 Antigravity 会话同目录的 task.md、implementation_plan.md 和 walkthrough.md？'
  }
  $items+=[pscustomobject]@{Name=(Split-Path $root -Leaf);Root=$root;Logs=@($logs|Select-Object -Unique);Preview='';Review=$review;CodexMode=$mode;AntigravityHook=$ag;Artifacts=$art}
}while(Confirm '再添加一个项目？')
if($items.Count -gt 0){[Console]::Write((ConvertTo-Json -InputObject $items -Depth 5))}
