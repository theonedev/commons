package io.onedev.commons.utils.command;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.apache.commons.lang3.Strings;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.pty4j.PtyProcess;
import com.pty4j.PtyProcessBuilder;
import com.pty4j.WinSize;

import io.onedev.commons.bootstrap.Bootstrap;
import io.onedev.commons.bootstrap.SecretMasker;
import io.onedev.commons.utils.StringUtils;

public class Commandline implements Serializable {
	
	private static final long serialVersionUID = 1L;

	public static final String EXECUTION_ID_ENV = "ONEDEV_COMMAND_EXECUTION_UUID";
	
	private static final Logger logger = LoggerFactory.getLogger(Commandline.class);
	
    private String executable;
    
    private List<String> args = new ArrayList<String>();
    
    private File workingDir;
    
    private long timeout; // timeout in seconds

    private PtyMode ptyMode;

	private ProcessKiller processKiller = new ProcessTreeKiller();
    
    private Map<String, String> envs = new HashMap<String, String>();
    
    public Commandline(String executable) {
        this.executable = executable.replace('/', File.separatorChar).replace('\\', File.separatorChar);
    }
    
    public Commandline args(List<String> args) {
    	this.args.clear();
		return addArgs(args);
    }

    public Commandline args(String... args) {
		this.args.clear();
		return addArgs(args);
    }
	
    public Commandline addArgs(String... args) {
    	for (String arg: args)
    		this.args.add(arg);
    	return this;
    }

    public Commandline addArgs(List<String> args) {
    	for (String arg: args)
    		this.args.add(arg);
    	return this;
    }
	
    public Commandline workingDir(File workingDir) {
    	this.workingDir = workingDir;
    	return this;
    }
    
    public File workingDir() {
    	return workingDir;
    }
    
    public Commandline timeout(long timeout) {
    	this.timeout = timeout;
    	return this;
    }
    
    public long timeout() {
    	return timeout;
    }
    
    public Commandline ptyMode(@Nullable PtyMode ptyMode) {
    	this.ptyMode = ptyMode;
    	return this;
    }
    
    @Nullable
    public PtyMode ptyMode() {
    	return ptyMode;
    }

	public Commandline processKiller(ProcessKiller processKiller) {
		this.processKiller = processKiller;
		return this;
	}

	public ProcessKiller processKiller() {
		return processKiller;
	}
    
    public String executable() {
    	return executable;
    }
    
    public List<String> args() {
    	return args;
    }
    
    public Map<String, String> envs() {
    	return envs;
    }
    
    public Commandline envs(Map<String, String> envs) {
    	this.envs = new HashMap<>(envs);
    	return this;
    }

    private static String toString(String executable, List<String> args) {
    	List<String> command = new ArrayList<String>();
    	command.add(executable);
    	command.addAll(args);

    	StringBuffer buf = new StringBuffer();
        for (String each: command) {
        	if (each.contains(" ") || each.contains("\t")) {
        		buf.append("\"").append(Strings.CS.replace(
        				each, "\n", "\\n")).append("\"").append(" ");
        	} else {
        		buf.append(Strings.CS.replace(
        				each, "\n", "\\n")).append(" ");
        	}
        }
        
        SecretMasker masker = SecretMasker.get();
        if (masker != null)
        	return masker.mask(buf.toString().trim());
        else
        	return buf.toString().trim();
    }

    @Override
    public String toString() {
		return toString(executable, args);
    }

    public Commandline clearArgs() {
        args.clear();
        return this;
    }
        
	private void log(String executable, List<String> arguments, File workingDir, Map<String, String> environments) {
        if (logger.isDebugEnabled()) {
    		logger.debug("Executing command: " + toString(executable, arguments));
    		if (logger.isTraceEnabled()) {
        		logger.trace("Command working directory: " + workingDir.getAbsolutePath());
        		StringBuffer buffer = new StringBuffer();
        		for (Map.Entry<String, String> entry: environments.entrySet())
        			buffer.append("	" + entry.getKey() + "=" + entry.getValue() + "\n");
        		logger.trace("Command execution environments:\n" + 
        				StringUtils.stripEnd(buffer.toString(), "\n"));
    		}
    	}

	}
		
	/**
	 * Run the command, check its exit code, and return its UTF-8 stdout with surrounding whitespace stripped.
	 */
	public String executeAndGetOutput() {
		var stdout = new ByteArrayOutputStream();
		execute(stdout, null).checkReturnCode();
		return stdout.toString(UTF_8).strip();
	}

	/**
	 * Various streams passed in will be closed after calling this method
	 *
	 * @param stdout
	 * @param stderr
	 * @return
	 */
	public ExecutionResult execute(@Nullable OutputStream stdout, @Nullable OutputStream stderr) {
		return execute(stdout, stderr, null);
	}

	/**
	 * Various stream passed in will be closed after executing this method
	 * @param stdout
	 * @param stderr
	 * @param stdin
	 * @return
	 */
	public ExecutionResult execute(@Nullable OutputStream stdout, @Nullable OutputStream stderr,
								   @Nullable InputStream stdin) {
		return execute(StreamPumper.pumpTo(stdout), StreamPumper.pumpTo(stderr), StreamPumper.pumpFrom(stdin));
	}

	/**
	 * Various handlers should close passed-in streams after dealing with it
	 *
	 * @param stdoutHandler
	 * @param stderrHandler
	 * @param stdinHandler
	 * @return
	 */
	public ExecutionResult execute(@Nullable Function<InputStream, Future<?>> stdoutHandler,
								   @Nullable Function<InputStream, Future<?>> stderrHandler,
								   @Nullable Function<OutputStream, Future<?>> stdinHandler) {
		if (stdoutHandler == null)
			stdoutHandler = StreamPumper.pumpTo(null);
		if (stderrHandler == null)
			stderrHandler = StreamPumper.pumpTo(null);
		if (stdinHandler == null)
			stdinHandler = StreamPumper.pumpFrom(null);

    	String executionId = UUID.randomUUID().toString();
    	Process process;

		File effectiveWorkingDir = workingDir;
		if (effectiveWorkingDir == null)
			effectiveWorkingDir = new File(".");

		// Bare names such as "git" come from PATH so a same-named file in the
		// working directory cannot hijack them. Relative paths still resolve here.
		String effectiveExecutable = executable;
		if (!new File(executable).isAbsolute() && executable.contains(File.separator)) {
			if (new File(effectiveWorkingDir, executable).isFile())
				effectiveExecutable = new File(effectiveWorkingDir, executable).getAbsolutePath();
			else if (new File(effectiveWorkingDir, executable + ".exe").isFile())
				effectiveExecutable = new File(effectiveWorkingDir, executable + ".exe").getAbsolutePath();
			else if (new File(effectiveWorkingDir, executable + ".bat").isFile())
				effectiveExecutable = new File(effectiveWorkingDir, executable + ".bat").getAbsolutePath();
			else if (new File(effectiveWorkingDir, executable + ".cmd").isFile())
				effectiveExecutable = new File(effectiveWorkingDir, executable + ".cmd").getAbsolutePath();
		}

		List<String> command = new ArrayList<String>();
		command.add(effectiveExecutable);
		command.addAll(args);

		if (ptyMode != null) {				
			PtyProcessBuilder processBuilder = new PtyProcessBuilder(command.toArray(new String[command.size()]));
			processBuilder.setDirectory(effectiveWorkingDir.getAbsolutePath());
			
			Map<String, String> ptyEnvironments = new HashMap<>(System.getenv());
			ptyEnvironments.putAll(envs);
			if (executionId != null)
				ptyEnvironments.put(EXECUTION_ID_ENV, executionId);
			processBuilder.setEnvironment(ptyEnvironments);
			
			log(effectiveExecutable, args, effectiveWorkingDir, ptyEnvironments);
	
			PtyProcess ptyProcess;
			try {
				ptyProcess = processBuilder.start();
			} catch (IOException e) {
				throw new RuntimeException(e);
			}
			ptyMode.setResizeSupport((rows, cols) -> {
				try {
					ptyProcess.setWinSize(new WinSize(cols, rows));
				} catch (Exception e) {
					logger.error("Error setting window size", e);
				}
			});
			process = ptyProcess;
		} else {			
			ProcessBuilder processBuilder = new ProcessBuilder(command);
			processBuilder.directory(effectiveWorkingDir);
			
			processBuilder.environment().putAll(envs);
			processBuilder.environment().put(EXECUTION_ID_ENV, executionId);
			
			log(effectiveExecutable, args, effectiveWorkingDir, processBuilder.environment());
	
			try {
				process = processBuilder.start();
			} catch (IOException e) {
				throw new RuntimeException(e);
			}
		}

		ExecutionResult result = new ExecutionResult(this);
		if (timeout != 0) {
			AtomicBoolean timedout = new AtomicBoolean(false);
			AtomicLong lastActiveTime = new AtomicLong(System.currentTimeMillis());

			class InputStreamWrapper extends InputStream {

				private final InputStream delegate;

				public InputStreamWrapper(InputStream delegate) {
					this.delegate = delegate;
				}

				@Override
				public int read() throws IOException {
					int readed = delegate.read();
					lastActiveTime.set(System.currentTimeMillis());
					return readed;
				}

				@Override
				public int read(byte[] b) throws IOException {
					int readed = delegate.read(b);
					lastActiveTime.set(System.currentTimeMillis());
					return readed;
				}

				@Override
				public int read(byte[] b, int off, int len) throws IOException {
					int readed = delegate.read(b, off, len);
					lastActiveTime.set(System.currentTimeMillis());
					return readed;
				}

				@Override
				public long skip(long n) throws IOException {
					return delegate.skip(n);
				}

				@Override
				public int available() throws IOException {
					return delegate.available();
				}

				@Override
				public void close() throws IOException {
					delegate.close();
				}

				@Override
				public synchronized void mark(int readlimit) {
					delegate.mark(readlimit);
				}

				@Override
				public synchronized void reset() throws IOException {
					delegate.reset();
				}

				@Override
				public boolean markSupported() {
					return delegate.markSupported();
				}

			}

			Thread thread = Thread.currentThread();
			AtomicBoolean stoppedRef = new AtomicBoolean(false);
			Bootstrap.executorService.execute(() -> {
				while (!stoppedRef.get()) {
					if (System.currentTimeMillis() - lastActiveTime.get() > timeout * 1000L) {
						timedout.set(true);
						thread.interrupt();
						break;
					} else {
						try {
							Thread.sleep(1000);
						} catch (InterruptedException e) {
						}
					}
				}
			});

			var stdoutFuture = stdoutHandler.apply(new InputStreamWrapper(process.getInputStream()));
			var stderrFuture = stderrHandler.apply(new InputStreamWrapper(process.getErrorStream()));
			var stdinFuture = stdinHandler.apply(process.getOutputStream());
			try {
				result.setReturnCode(process.waitFor());
			} catch (InterruptedException e) {
				processKiller.kill(process, executionId);
				if (timedout.get())
					throw new RuntimeException(new TimeoutException());
				else
					throw new RuntimeException(e);
			} finally {
				stoppedRef.set(true);
				waitFor(stdoutFuture, stderrFuture, stdinFuture);
			}
		} else {
			var stdoutFuture = stdoutHandler.apply(process.getInputStream());
			var stderrFuture = stderrHandler.apply(process.getErrorStream());
			var stdinFuture = stdinHandler.apply(process.getOutputStream());
			try {
				result.setReturnCode(process.waitFor());
			} catch (InterruptedException e) {
				processKiller.kill(process, executionId);
				throw new RuntimeException(e);
			} finally {
				waitFor(stdoutFuture, stderrFuture, stdinFuture);
			}
		}
        return result;
    }

	private void waitFor(Future<?>... futures) {
		for (var future: futures) {
			try {
				future.get();
			} catch (InterruptedException | ExecutionException e) {
				throw new RuntimeException(e);
			}
		}
	}

}
