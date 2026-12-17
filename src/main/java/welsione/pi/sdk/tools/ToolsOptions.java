package welsione.pi.sdk.tools;

/** Per-tool options bundle (pi's {@code ToolsOptions}). */
public final class ToolsOptions {
    public ReadToolOptions read;
    public BashToolOptions bash;
    public PowerShellToolOptions powershell;
    public WriteToolOptions write;
    public EditToolOptions edit;
    public GrepToolOptions grep;
    public FindToolOptions find;
    public LsToolOptions ls;

    public ToolsOptions read(ReadToolOptions value) { read = value; return this; }
    public ToolsOptions bash(BashToolOptions value) { bash = value; return this; }
    public ToolsOptions powershell(PowerShellToolOptions value) { powershell = value; return this; }
    public ToolsOptions write(WriteToolOptions value) { write = value; return this; }
    public ToolsOptions edit(EditToolOptions value) { edit = value; return this; }
    public ToolsOptions grep(GrepToolOptions value) { grep = value; return this; }
    public ToolsOptions find(FindToolOptions value) { find = value; return this; }
    public ToolsOptions ls(LsToolOptions value) { ls = value; return this; }
}
