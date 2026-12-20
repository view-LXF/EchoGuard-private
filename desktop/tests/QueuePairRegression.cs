using System;
using System.Collections.Generic;

namespace EchoGuardDesktop
{
    // Exercise production rules on fixed strings, without a microphone, recognizer
    // or a Windows installation. These are regressions, not a speech accuracy set.
    internal static class QueuePairRegression
    {
        static int checks;
        static void Check(bool ok, string label)
        {
            ++checks;
            if (!ok) throw new Exception(label);
        }

        static WatchTask Ticket(string code)
        {
            return new WatchTask { Id = code, Keyword = code, Category = TaskCategory.QUEUE_NUMBER };
        }

        static bool Manual(PinyinFuzzyMatcher.MatchResult match)
        {
            return match != null && match.Level == MatchLevel.FUZZY_SUSPECT &&
                match.Confidence < match.Task.HighThreshold && match.Confidence >= match.Task.FuzzyThreshold;
        }

        static int Early(WatchTask task, string text)
        {
            var tracker = new SpeechEventTracker(true);
            tracker.Offer(QueueNumberMatcher.MatchNumber(text, task), 16000);
            return tracker.PollInstantWake(16000).Count;
        }

        static NoiseReviewResult Review(string target, string primary, string denoised, string alt, bool strict)
        {
            return NoiseReviewPipeline.Run(primary, new short[0], new[] { Ticket(target) }, 0,
                pcm => denoised, pcm => new[] { alt }, strict);
        }

        static void Replay(string version)
        {
            const string e = "请一十七号顾客到前台聚餐";
            const string e2 = "请一四十七十七号顾客到前台聚餐";
            const string eAlt = "请一四十七号顾客到前台聚餐";
            const string h = "请取十五号顾客到前台聚餐";
            const string h2 = "请爱情十五号顾客到前采取餐";
            const string b = "情比二百领悟好顾客到前台聚餐";
            foreach (var pair in new[] { new[] { "E47", e }, new[] { "H15", h }, new[] { "B205", b } })
            {
                var ticket = Ticket(pair[0]);
                Check(Early(ticket, pair[1]) == 0, "unexpected early alert " + pair[0]);
                Check(QueueNumberMatcher.LiveQueue(QueueNumberMatcher.MatchNumber(pair[1], ticket)) == null,
                    "unexpected direct alert " + pair[0]);
            }
            Check(Review("E47", e, e2, eAlt, true).Match == null, "explicit seventeen must block E47");
            Check(Review("H15", h, h2, "", true).Match == null, "ambiguous prefix must not create H");
            var result = Review("B205", b, b, "", true);
            Check(result.Match == null, "unexpected B205 recovery");
            Console.WriteLine("{0}: strict E47 MISS / H15 MISS / B205 {1}", version,
                result.Match == null ? "MISS" : result.Path);
            Console.WriteLine("legacy controls E47 consensus={0}, H15 review={1}, B205 main review={2}",
                Manual(Review("E47", e, e2, eAlt, false).Match),
                Manual(Review("H15", h, h2, "", false).Match),
                Manual(QueueNumberMatcher.MatchNumber(b, Ticket("B205"))));

            var task = Ticket("B205");
            const string complete = "请B205号顾客取餐";
            Check(Early(task, complete) == 1, "clear ticket should still wake");
            Check(Manual(NoiseReviewPolicy.Choose("没听清", complete, new[] { task }, 0)), "confirmed review");
            Check(Manual(DialectReviewPolicy.Choose("没听清", complete, new[] { task }, 0)), "confirmed dialect");
            foreach (string text in new[] { "请B205号取餐窗口", "请到B205号窗口", "请205号顾客取餐",
                                            "请A205号顾客取餐", "请B2050号顾客取餐", "请B206号顾客取餐" })
            {
                Check(Early(task, text) == 0, "control woke user " + text);
                Check(NoiseReviewPolicy.Choose(text, complete, new[] { task }, 0) == null, "denoise " + text);
                Check(DialectReviewPolicy.Choose(text, complete, new[] { task }, 0) == null, "dialect " + text);
            }
            Check(Review("D38", "请第三十八号顾客取餐", "请D38号顾客取餐", "请弟三十八号顾客取餐", true)
                .Match == null, "ordinal restored as D");
            bool old = version == "before";
            var padded = Ticket("B0205");
            const string paddedCall = "请B0205号顾客取餐";
            foreach (var spoken in new[] { "下一位是205号顾客取餐", "叫号为 205号顾客", "下一位，为：205号" })
            {
                Check((NoiseReviewPolicy.Choose(spoken, complete, new[] { task }, 0) != null) == old, "missing prefix");
                Check((DialectReviewPolicy.Choose(spoken, complete, new[] { task }, 0) != null) == old, "dialect prefix");
                Check((Review("B205", spoken, "", complete, true).Match != null) == old, "consensus prefix");
            }
            foreach (var spoken in new[] { "请B205", "请比二百零五" })
            {
                Check((NoiseReviewPolicy.Choose(spoken, paddedCall, new[] { padded }, 0) != null) == old, "extra zero");
                Check((DialectReviewPolicy.Choose(spoken, paddedCall, new[] { padded }, 0) != null) == old, "dialect zero");
            }
            Check(Early(Ticket("A038"), "请A38号顾客取餐，A038号患者") == (old ? 1 : 0), "borrowed boundary");
            Check(Early(Ticket("A038"), "请A038号顾客取餐，A38号患者") == 1, "own boundary");
            var tickets = new[] { Ticket("A0205"), task };
            var notified = new HashSet<string> { "A0205" };
            const string a = "请A0205号顾客取餐";
            const string wrong = "请A205号顾客取餐";
            Check((DialectReviewPolicy.Choose(a, wrong + "，" + complete, tickets, 0, notified) != null) == old,
                "second decoder omitted prior ticket zero");
            Check((DialectReviewPolicy.Choose(wrong, a + "，" + complete, tickets, 0, notified) != null) == old,
                "primary omitted prior ticket zero");
            Check(Manual(DialectReviewPolicy.Choose(a, a + "，" + complete, tickets, 0, notified)),
                "two genuine distinct calls");
            Check(Manual(DialectReviewPolicy.Choose(a, wrong + "，" + complete, tickets, 0, notified, false)),
                "legacy replay changed");
            Console.WriteLine("bare prefix / padded number / borrowed early cue / notified ticket controls: " +
                (old ? "reproduced" : "blocked"));
        }

        public static void Main(string[] args)
        {
            Replay(args[0]);
            Console.WriteLine("PASS {0} {1} C# rule assertions", args[0], checks);
        }
    }
}
