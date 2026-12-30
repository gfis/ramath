/*  FixConverter: from infix to postfix and vice versa
 *  @(#) $Id $
 *  2026-12-30, Georg Fischer: copied from Postfix (Claude)
 */
/*
 * Copyright 2026 Dr. Georg Fischer <dr dot georg dot fischer at gmail dot kom>
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.teherba.ramath.parse;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Converts between infix expressions (with parentheses) and postfix
 * (reverse polish notation, RPN) strings in a tab-separated .seq4 file.
 *
 * <pre>
 * Usage:
 *   java -jar postfix.jar [-d debug] [-p priofile] [-ci source_column] [-co target_column]
 *       [-s sep] {-to|-from} [infile.seq4]
 *   -d  mode       0=no debugging output, 1=some, 2=more
 *   -ci column     source column (default: 1)
 *   -co column     target column (default: same as -ci)
 *   -p  file       read priorities (oper prio) of operators and/or number of
 *                  arguments (fname narg) of functions; replaces the default priorities
 *   -s  sep        separator for postfix strings (default: ",")
 *   -to            infix -&gt; postfix (default)
 *   -from          postfix -&gt; infix
 * </pre>
 *
 * Without input files, standard input is read.
 * Port of postfix.pl (Georg Fischer, 2026).
 */
public class FixConverter {

  private static final int MAX_PRIO = 2906;
  private static final String PSEUDO_0 = "_0";
  private static final String UNARY_MINUS = "~";

  private static final Pattern RECORD = Pattern.compile("[A-Z]\\d{6}\\t");
  private static final Pattern WORD = Pattern.compile("\\w+");
  private static final Pattern TOKEN = Pattern.compile("\\w+|\\W");
  private static final Pattern DIGITS_LETTER = Pattern.compile("(\\d+)([a-zA-Z])");
  private static final Pattern BLANK = Pattern.compile(" *");
  private static final Pattern HAS_LOWERCASE = Pattern.compile("[a-z]");
  /** Operators whose right operand needs parentheses on equal priority. */
  private static final Pattern RIGHT_ASSOC_GUARD = Pattern.compile("[\\-/]|neg");

  private final Map<String, Integer> prios = new HashMap<>();
  private final Map<String, Integer> fargs = new HashMap<>();

  private int debug = 0;
  private int srcCol = 1;
  private int tarCol = srcCol;
  private String sep = ",";
  private boolean toPostfix = true;
  private String aseqno = "";
  private String infileName = "";

  /**
   * No-args constructor.
   */
  public FixConverter() {
  }

  /**
    Set the default priorities and function names.
  */
  private void defaultConfiguration() {
    // default priorities of operators
    prios.put("^", 6);
    prios.put("*", 5);
    prios.put("/", 5);
    prios.put("+", 4);
    prios.put("-", 4);
    prios.put("~", 4);   // unary "-"
    prios.put("neg", 4); // unary "-"
    prios.put("<", 3);
    prios.put(">", 3);
    // default function names
    for (String f : ("neg abs dif diff eta exp int inv lambertW log rev sqrt"
        + " cos cot csc sec sin tan acos acot acsc asec asin atan"
        + " cosh coth csch sech sinh tanh acosh acoth acsch asech asinh atanh"
        + " agm pow"
        ).split(" ")) {
      fargs.put(f, -1);
    }
  }

  /**
    Read operator priorities and function names and
    replace the default priorities and function names with them.
    The file has the following structure:
    <ul>
    <li>lines with whitespace separated operators; the priority increases with each line</li>
    <li>blank line</li>
    <li>lines with whitespace separated function names</li>
    </ul>
    @param fileName read from this file
  */
  private void readConfiguration(String fileName)  {
    BufferedReader reader; // Reader for the input file
    String line = null; // current line from text file
    prios.clear();
    prios.put("(", MAX_PRIO); // parentheses always have the highest priority
    try {
      ReadableByteChannel lineChannel = (new FileInputStream(fileName)).getChannel();
      reader = new BufferedReader(Channels.newReader(lineChannel , "UTF-8"));
      int state = 1; // in priorities
      int prio = 2; // increment for each line
      while ((line = reader.readLine()) != null) { // read and process lines
        line = line.strip();
        if (line.length() == 0) { // .isBlank()
          state = 2; // function names are following
        } else {
          switch (state) {
            default:
            case 1: // priorities 
              prio ++;
              for (String operator : line.split("\\s+")) {
                prios.put(operator, prio);
              }
              break;
            case 2: // function names
              for (String name : line.split("\\s+")) {
                fargs.put(name, -1);
              }
              break;
          } // switch (state)
        } // non-blank
      } // while line
    } catch (IOException e) {
      System.err.println("** FixConverter: cannot read " + fileName);
    }
  }

  // ------------------------------------------------- infix -> postfix

  private static List<String> tokenize(String expression) {
    String source = expression.replace(" ", "");                     // remove all spaces
    source = "(" + source + ")";                                     // enclose for unary "-" test
    source = source.replace("arc", "a");                             // arctan -> atan
    source = DIGITS_LETTER.matcher(source).replaceAll("$1*$2");      // 2n -> 2*n
    source = source.replace(")(", ")*(");                            // )( -> )*(
    source = source.replace("(+", "(");                              // remove unary "+"
    source = source.replace("(-", "(" + PSEUDO_0 + UNARY_MINUS);     // unary: "(-" -> "(_0~"
    List<String> tokens = new ArrayList<>();
    var matcher = TOKEN.matcher(source);
    while (matcher.find()) {
      tokens.add(matcher.group());
    }
    return tokens;
  }

  private List<String> parse(List<String> tokens) {
    if (debug >= 1) {
      System.out.print("# " + aseqno + "\ttokens = " + String.join(" ", tokens) + "\n");
    }
    List<String> result = new ArrayList<>();
    List<String> stack = new ArrayList<>();
    for (int itok = 0; itok < tokens.size(); itok++) {
      String token = tokens.get(itok);
      if (token.equals(" ")) {
        // ignore spaces
      } else if (WORD.matcher(token).matches()) {
        boolean functionName = itok < tokens.size() - 1 && tokens.get(itok + 1).equals("(");
        if (functionName) {
          stack.add(token);
        } else {
          append(result, token); // variable name or number
        }
      } else if (token.equals(",")) {
        popToOpenParen(stack, result);
      } else if (token.equals("(")) {
        stack.add(token);
      } else if (token.equals(")")) {
        popToOpenParen(stack, result);
        if (!stack.isEmpty() && top(stack).equals("(")) {
          stack.remove(stack.size() - 1);
          if (!stack.isEmpty() && fargs.containsKey(top(stack))) { // is a function name
            append(result, popOr(stack, ""));
          }
        } else {
          System.out.print("missing corresponding \"(\"\n");
          break;
        }
      } else { // token should be an operator with 2 arguments
        Integer prio = prios.get(token);
        if (prio == null) {
          System.out.print("wrong operator \"" + token + "\"\n");
          break;
        }
        while (!stack.isEmpty() && !top(stack).equals("(")
            && prios.getOrDefault(top(stack), 0) >= prio) {
          append(result, popOr(stack, ""));
        }
        stack.add(token);
      }
      if (debug >= 2) {
        System.out.print("# token " + token + "\t stack[0.." + (stack.size() - 1) + "]: "
            + String.join(";", stack) + "\t\tresult: " + String.join(",", result) + "\n");
      }
    }
    while (!stack.isEmpty()) {
      append(result, popOr(stack, ""));
    }
    return result;
  }

  private static void popToOpenParen(List<String> stack, List<String> result) {
    while (!stack.isEmpty() && !top(stack).equals("(")) {
      append(result, popOr(stack, ""));
    }
  }

  private static void append(List<String> result, String token) {
    if (token.equals(PSEUDO_0)) {
      return; // ignore
    }
    result.add(token.equals(UNARY_MINUS) ? "neg" : token);
  }

  private static String top(List<String> stack) {
    return stack.get(stack.size() - 1);
  }

  private static <T> T popOr(List<T> stack, T fallback) {
    return stack.isEmpty() ? fallback : stack.remove(stack.size() - 1);
  }

  // ------------------------------------------------- postfix -> infix
  /**
   * Conditionally enclose an operand with parentheses.
   * @param operand the operand
   * @param cond condition
   * @return the modified operand
   */
  private static String wrap(String operand, boolean cond) {
    return cond ? "(" + operand + ")" : operand;
  } // wrap

  /**
   * Generate an infix epression from a list of postfix tokens.
   * @param tokens postfix string
   * @return infix expression
   */
  private String generate(List<String> tokens) {
    if (debug >= 1) {
      System.out.print("# " + aseqno + "\ttokens = " + String.join(" ", tokens) + "\n");
    }
    List<String> operands = new ArrayList<>();
    List<Integer> priorities = new ArrayList<>();
    for (String token : tokens) {
      if (BLANK.matcher(token).matches()) {
        // ignore empty/spaces - should not happen
      } else if (WORD.matcher(token).matches() && !token.equals("neg")) {
        Integer argCount = fargs.get(token);
        if (argCount != null) { // function: pop the parameters, build the call and push it
          String list = popOr(operands, "") + ")"; // at least 1 argument
          popOr(priorities, 0);
          for (int n = argCount - 1; n > 0; n--) { // prepend additional arguments
            list = popOr(operands, "") + ", " + list;
            popOr(priorities, 0);
          }
          operands.add(token + "(" + list);
        } else { // variable name or number
          operands.add(token);
        }
        priorities.add(MAX_PRIO);
      } else { // operator
        Integer prioObj = prios.get(token);
        if (prioObj == null) {
          System.out.print("# wrong operator \"" + token + "\"\n");
          break;
        }
        int priop = prioObj;
        String opnd2 = popOr(operands, "");
        int prio2 = popOr(priorities, 0);
        String right = wrap(opnd2, prio2 < priop || (prio2 == priop && RIGHT_ASSOC_GUARD.matcher(token).find()));
        String opnd1;
        int prio1;
        String expr;
        if (token.equals("neg")) { // unary minus
          opnd1 = "0";
          prio1 = MAX_PRIO;
          expr = "-" + right;
        } else {
          opnd1 = popOr(operands, "");
          prio1 = popOr(priorities, 0);
          String left = wrap(opnd1, prio1 < priop || (prio1 == priop && token.contains("^")));
          expr = left + token + right;
        }
        if (debug >= 2) {
          System.out.print("# " + aseqno + " opnd1=" + opnd1 + "." + prio1
              + " opnd2=" + opnd2 + "." + prio2 + "\n");
        }
        operands.add(expr);
        priorities.add(priop);
      }
      if (debug >= 2) {
        System.out.print("# token " + token + "\t stack[0.." + (operands.size() - 1) + "]: "
            + String.join(";", operands) + " prios="
            + String.join(".", priorities.stream().map(String::valueOf).toArray(String[]::new)) + "\n");
      }
    }
    return operands.isEmpty() ? "" : operands.get(operands.size() - 1);
  } // generate

  // ------------------------------------------------------ file I/O

  /** 
   * Filter a file and write the modified output lines to STDOUT.
   * @param fileName read from this file
   */
  private void processFile(String fileName) {
    BufferedReader reader; // Reader for the input file
    String srcEncoding = "UTF-8"; // Encoding of the input file
    String rawLine = null; // current line from text file
    try {
      if (fileName == null || fileName.length() <= 0 || fileName.equals("-")) {
        reader = new BufferedReader(new InputStreamReader(System.in, srcEncoding));
      } else {
        ReadableByteChannel lineChannel = (new FileInputStream(fileName)).getChannel();
        reader = new BufferedReader(Channels.newReader(lineChannel , srcEncoding));
      }
      while ((rawLine = reader.readLine()) != null) {
        if (!RECORD.matcher(rawLine).lookingAt()) {
          return;
        }
        String line = rawLine.trim();
        String[] fields = line.split("\t");
        aseqno = fields[0];
        String callcode = fields.length > 1 ? fields[1] : "";
        List<String> parms = new ArrayList<>();
        for (int i = 2; i < fields.length; i++) {
          parms.add(fields[i]);
        }
        if (debug >= 1) {
          System.out.print("----\n# " + line + "\n");
        }
        String source = srcCol < parms.size() ? parms.get(srcCol) : "";
        String target;
        if (toPostfix) {
          target = String.join(sep, parse(tokenize(source)));
        } else {
          List<String> tokens = source.isEmpty()
              ? new ArrayList<>()
              : Arrays.asList(source.split(Pattern.quote(sep)));
          target = generate(tokens);
        }
        while (parms.size() <= tarCol) {
          parms.add("");
        }
        parms.set(tarCol, target);
        List<String> row = new ArrayList<>();
        row.add(aseqno);
        row.add(callcode);
        row.addAll(parms);
        System.out.print(String.join("\t", row) + "\n");
      } // while ! eof
      reader.close();
    } catch (Exception exc) {
      System.err.println(exc.getMessage());
      System.err.println("# offending line: \"" + rawLine);
    } // try
  } // processFile

  /**
   * Evaluate commandline options
   * @param args white-space separated elements of the commandline
   * @return index of first non-option or filename
   */
  private int parseOptions(String[] args) throws IOException {
    int iarg = 0;
    // set the default options
    debug = 0;
    srcCol = 1;
    tarCol = srcCol;
    sep = ",";
    toPostfix = true;
    String prioName = ""; // assume no "-p" option
    while (iarg < args.length && args[iarg].startsWith("-")) { // consume all options
      String opt = args[iarg ++];
      if (false) {
      } else if (opt.equals    ("-ci")     ) {
        try {
          srcCol = Integer.parseInt(args[iarg ++]);
        } catch (Exception exc) { // take default
        }
        tarCol = srcCol;
      } else if (opt.equals    ("-co")     ) {
        try {
          tarCol = Integer.parseInt(args[iarg ++]);
        } catch (Exception exc) { // take default
        }
      } else if (opt.equals    ("-d")     ) {
        try {
          debug = Integer.parseInt(args[iarg ++]);
        } catch (Exception exc) { // take default
        }
      } else if (opt.equals    ("-from")  ) {
        toPostfix = false;
      } else if (opt.equals    ("-h") || opt.equals("--help")) {
        System.out.println("Convert a file in seq4 format from infix to postfix notation or vice versa\n"
            + "Usage:\n"
            + "  java -jar postfix.jar [-d debug] [-p priofile] [-ci source_column] [-co target_column]\n"
            + "      [-s sep] {-to|-from} [infile.seq4]\n"
            + "  -ci column     source parameter column (default: 1 = $(PARM1))\n"
            + "  -co column     target parameter column (default: same as -ci)\n"
            + "  -p  file       read operator priorities and function names from this file\n"
            + "  -s  sep        separator for postfix strings (default: \",\")\n"
            + "  -to            infix   -> postfix (default)\n"
            + "  -from          postfix -> infix\n"
            + "  -d  mode       0 = no debugging output, 1 = some, 2 = more\n"
            + "  -h  -help      this text\n"
            );
        System.exit(0);
      } else if (opt.equals    ("-p")     ) {
        prioName  = args[iarg ++];
      } else if (opt.equals    ("-s")     ) {
        sep       = args[iarg ++];
      } else if (opt.equals    ("-to")    ) {
        toPostfix = true;
      } else {
        System.err.println("** FixConverter: invalid option: \"" + opt + "\"");
      }
    } // while args
    if (prioName.length() == 0) {
      defaultConfiguration();
    } else {
      readConfiguration(prioName);
    }
    return iarg;
  }

  /** Main method, filter file(s) and write the copy to STDOUT.
   *  @param args command line arguments: options and filename(s)
   */
  public static void main(String[] args) {
    int status = 0;
    try {
      FixConverter postfix = new FixConverter();
      int iarg = postfix.parseOptions(args); 
          // remaining command line arguments: none (read from STDIN) or input filenames
      if (iarg >= args.length) {
        postfix.processFile("-");
      } else {
        while (iarg < args.length) {
          postfix.processFile(args[iarg ++]);
        }
      }
    } catch (IllegalArgumentException exc) {
      System.err.println(exc.getMessage());
      status = 2;
    } catch (IOException exc) {
      System.err.println(exc.getMessage());
      status = 2;
    }
    if (status != 0) {
      System.exit(status);
    }
  }

}
