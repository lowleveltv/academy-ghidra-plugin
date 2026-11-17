package academy.ghidra;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import ghidra.program.model.address.Address;
import ghidra.program.model.listing.Function;
import ghidra.program.model.listing.FunctionIterator;
import ghidra.program.model.listing.Program;
import ghidra.program.model.symbol.SourceType;

/**
 * The fixed set of things the academy may ask of a learner's Ghidra. Nothing
 * else is answered: there is no way to run a script or read a file.
 *
 * <p>Every command answers only about a <em>course binary</em>: a program
 * whose SHA-256 is on the list the server sent at connection (files the
 * academy publishes). For anything else the reply is {@code not_course_binary}
 * and nothing about the program leaves the machine, so a learner's own
 * reversing work stays private.
 *
 * <p>Addresses are passed as offsets from the program's image base, which
 * don't depend on where the learner imported it.
 */
public final class Commands {

	public static final Set<String> NAMES = Set.of("program_info", "function_at", "functions", "goto");
	static final int MAX_FUNCTIONS = 10_000;

	/** A request that can't be answered; code is a short machine word. */
	public static final class CommandException extends Exception {
		public final String code;

		CommandException(String code, String message) {
			super(message);
			this.code = code;
		}
	}

	private final ProgramHost host;
	private volatile Set<String> courseBinaries = Set.of();

	public Commands(ProgramHost host) {
		this.host = host;
	}

	public void setCourseBinaries(Collection<String> sha256s) {
		courseBinaries = Set.copyOf(sha256s.stream().map(s -> s.toLowerCase(Locale.ROOT)).toList());
	}

	public static String sha256(Program program) {
		String sha = program.getExecutableSHA256();
		return sha == null ? null : sha.toLowerCase(Locale.ROOT);
	}

	public boolean isCourseBinary(Program program) {
		String sha = program == null ? null : sha256(program);
		return sha != null && courseBinaries.contains(sha);
	}

	/**
	 * What the server is told about the open program: null for none,
	 * {course: false} for a program that isn't a course binary, and its name
	 * and hash only for one that is.
	 */
	public JsonObject programSummary() {
		Program program = host.currentProgram();
		if (program == null) {
			return null;
		}
		JsonObject out = new JsonObject();
		if (!isCourseBinary(program)) {
			out.addProperty("course", false);
			return out;
		}
		out.addProperty("course", true);
		out.addProperty("name", program.getName());
		out.addProperty("sha256", sha256(program));
		return out;
	}

	public JsonElement handle(String command, JsonObject args) throws CommandException {
		if (!NAMES.contains(command)) {
			throw new CommandException("unknown_command", "This version of the plugin doesn't know " + command + ".");
		}
		Program program = host.currentProgram();
		if (program == null) {
			throw new CommandException("no_program", "No program is open in Ghidra.");
		}
		if (!isCourseBinary(program)) {
			throw new CommandException("not_course_binary", "The open program isn't a course binary.");
		}
		return switch (command) {
			case "program_info" -> programInfo(program);
			case "function_at" -> functionAt(program, address(program, args));
			case "functions" -> functions(program);
			case "goto" -> goTo(address(program, args));
			default -> throw new CommandException("unknown_command", command);
		};
	}

	private JsonObject programInfo(Program program) {
		JsonObject out = new JsonObject();
		out.addProperty("name", program.getName());
		out.addProperty("sha256", sha256(program));
		out.addProperty("image_base", "0x" + Long.toHexString(program.getImageBase().getOffset()));
		out.addProperty("language", program.getLanguageID().toString());
		out.addProperty("function_count", program.getFunctionManager().getFunctionCount());
		return out;
	}

	private JsonObject functionAt(Program program, Address address) throws CommandException {
		Function f = program.getFunctionManager().getFunctionContaining(address);
		if (f == null) {
			throw new CommandException("no_function", "There's no function at that address.");
		}
		return describe(program, f, true);
	}

	private JsonObject functions(Program program) {
		JsonArray list = new JsonArray();
		FunctionIterator it = program.getFunctionManager().getFunctions(true);
		boolean truncated = false;
		while (it.hasNext()) {
			if (list.size() >= MAX_FUNCTIONS) {
				truncated = true;
				break;
			}
			list.add(describe(program, it.next(), false));
		}
		JsonObject out = new JsonObject();
		out.add("functions", list);
		out.addProperty("truncated", truncated);
		return out;
	}

	private JsonObject goTo(Address address) throws CommandException {
		if (!host.goTo(address)) {
			throw new CommandException("no_ui", "Ghidra has no listing open to move.");
		}
		JsonObject out = new JsonObject();
		out.addProperty("moved", true);
		return out;
	}

	private static JsonObject describe(Program program, Function f, boolean withSignature) {
		JsonObject out = new JsonObject();
		out.addProperty("entry", offset(program, f.getEntryPoint()));
		out.addProperty("name", f.getName());
		// Named by the learner, as opposed to Ghidra's FUN_ default, an
		// import, or analysis.
		out.addProperty("user_named", f.getSymbol().getSource() == SourceType.USER_DEFINED);
		if (withSignature) {
			out.addProperty("signature", f.getPrototypeString(false, false));
		}
		return out;
	}

	private static long offset(Program program, Address address) {
		return address.subtract(program.getImageBase());
	}

	private static Address address(Program program, JsonObject args) throws CommandException {
		JsonElement value = args == null ? null : args.get("offset");
		if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
			throw new CommandException("bad_args", "Give an offset from the image base as a number.");
		}
		long offset = value.getAsLong();
		if (offset < 0 || offset > 0xffff_ffffL) {
			throw new CommandException("bad_args", "That offset is out of range.");
		}
		try {
			return program.getImageBase().add(offset);
		}
		catch (Exception e) {
			throw new CommandException("bad_args", "That offset is outside the program's address space.");
		}
	}
}
