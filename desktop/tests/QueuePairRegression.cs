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
            return NoiseReviewPipeline.Run(primary, new short[800], new[] { Ticket(target) }, 0,
                pcm => denoised, pcm => new[] { alt }, strict);
        }

        static void CheckHundreds(string version)
        {
            const string noisy = "情比二百领悟好顾客到前台聚餐";
            var b = Ticket("B205");
            Check(QueueNumberMatcher.Extract(noisy)[0].Digits == "200", "global homophone substitution");
            Check(Manual(QueueNumberMatcher.MatchNumber(noisy, b)), "legacy fuzzy score changed");
            if (version == "before") return;
            foreach (string secondary in new[] { noisy, "请 比 二百 领悟 好 顾客 取餐", "请比二百零五号顾客取餐", "请B205号顾客取餐" })
            {
                var result = Review("B205", noisy, secondary, "", true);
                Check(Manual(result.Match) && result.Match.Task.Keyword == "B205" && result.Path == "denoise",
                    "bounded B205 review");
                Check(result.Match.MatchedSnippet == secondary && result.ReviewedText == secondary,
                    "never rewrite the transcript in the alert");
            }
            foreach (var pair in new[] { new[] { "A305", "请A三百领悟号顾客取件" },
                                         new[] { "H705", "请艾尺七百领悟号旅客" } })
            {
                Check(Manual(Review(pair[0], pair[1], pair[1], "", true).Match), "other explicit prefix");
                Check(Early(Ticket(pair[0]), pair[1]) == 0, "uncertain ending woke user");
            }
            foreach (var other in new[] { "205", "A205", "D205", "B25", "B200", "B206", "B0205", "B2050", "B205A" })
            {
                Check(Review(other, noisy, noisy, "", true).Match == null, "cross-ticket recovery " + other);
                Check(Early(Ticket(other), noisy) == 0, "cross-ticket early wake " + other);
            }
            Check(QueueNumberMatcher.LiveQueue(QueueNumberMatcher.MatchNumber(noisy, Ticket("B200"))) == null,
                "unclear tail assigned to B200");
            Check(Early(Ticket("B200"), "请比二百号顾客取餐") == 1, "genuine B200");
            foreach (string other in new[] { "", "请比二百号顾客", "请比二百零六号顾客", "请二百领悟号顾客",
                "请A二百领悟号顾客", "请第二百领悟号顾客", "请比二十领悟号顾客", "请比二百领悟人生",
                "请比二百领悟六号顾客", "请比二百领悟号取餐窗口", "请到比二百领悟号顾客", "请比二百领悟号",
                noisy + "，请B200号", "请B206号顾客，" + noisy, "请B0205号顾客", "请B2050号顾客" })
            {
                Check(Review("B205", noisy, other, "请B205号顾客", true).Match == null, "conflicting denoise " + other);
                Check(Review("B205", other, noisy, "", true).Match == null, "conflicting primary " + other);
            }
            Check(Review("B25", "请比二十领悟号顾客", "请比二十领悟号顾客", "", true).Match == null,
                "a tens expression must not turn into 25");
            Check(Review("B205", noisy, noisy, "", false).Match == null, "legacy review changed");
            Check(DialectReviewPolicy.Choose(noisy, "请B200号顾客", new[] { Ticket("B200") }, 0) == null,
                "dialect reassigned an unclear ending");
            foreach (var tasks in new[] { new[] { b, Ticket("B200") }, new[] { Ticket("B0205"), b },
                new[] { b, Ticket("205") }, new[] { Ticket("B205"), b } })
            {
                Check(NoiseReviewPipeline.Run(noisy, new short[800], tasks, 0, pcm => noisy,
                    pcm => new[] { "请B200号顾客" }, true).Match == null, "competing ticket");
            }
            foreach (var weak in new[] { "啊", "嗯", "医", "弟", "比比", "请比" })
            {
                string phrase = "请" + weak + "二百领悟号顾客";
                foreach (string letter in new[] { "A", "N", "E", "D", "B" })
                {
                    Check(Review(letter+"205", phrase, phrase, "", true).Match == null, "weak prefix recovery");
                    var wrong = Ticket(letter+"200");
                    Check(QueueNumberMatcher.LiveQueue(QueueNumberMatcher.MatchNumber(phrase, wrong)) == null,
                        "truncated weak prefix");
                }
            }
            foreach (var phrase in new[] { noisy+"，谢谢", "请比二百领悟号", "请比二百领悟领悟号顾客" })
            {
                var shorter = Ticket("B200");
                Check(QueueNumberMatcher.LiveQueue(QueueNumberMatcher.MatchNumber(phrase, shorter)) == null,
                    "truncated shorter reading");
                Check(Review("B200", phrase, "请B200号顾客", "请B200号顾客", true).Match == null, "truncated review");
                Check(Early(shorter, phrase+"，请B200号顾客取餐") == 1, "separate B200 customer");
            }
#if !PAIR_BASELINE
            var batch = new[] { b, Ticket("A31"), Ticket("A32"), Ticket("A33"), Ticket("A34"),
                Ticket("A35"), Ticket("A36"), Ticket("A37") };
            var all = new List<WatchTask>(batch) { Ticket("B200") };
            Check(NoiseReviewPipeline.Run(noisy, new short[800], batch, 100, pcm => noisy,
                pcm => new string[0], true, all).Match == null, "ninth active ticket");
            all[8].ExpiresAtMs = 100;
            Check(Manual(NoiseReviewPipeline.Run(noisy, new short[800], batch, 100, pcm => noisy,
                pcm => new string[0], true, all).Match), "expired competing ticket");
            b.ExpiresAtMs = 100;
            Check(NoiseReviewPipeline.Run(noisy, new short[800], batch, 100, pcm => noisy,
                pcm => new string[0], true, all).Match == null, "expired B205");
            b.ExpiresAtMs = null;
#endif
            var gate = Ticket("12B");
            gate.Category = TaskCategory.STATION_GATE;
            Check(Manual(NoiseReviewPipeline.Run(noisy, new short[800], new[] { gate }, 0, pcm => noisy,
                pcm => new[] { "请到12B检票口" }, true).Match), "unrelated gate review");
            b.HighThreshold = .72f;
            Check(Manual(NoiseReviewPipeline.Run(noisy, new short[800], new[] { b }, 0, pcm => noisy,
                pcm => new string[0], true).Match), "low high threshold");
            b.FuzzyThreshold = .72f;
            Check(NoiseReviewPipeline.Run(noisy, new short[800], new[] { b }, 0, pcm => noisy,
                pcm => new string[0], true).Match == null, "no safe review score");
            b.IsActive = false;
            b.FuzzyThreshold = .65f;
            Check(NoiseReviewPipeline.Run(noisy, new short[800], new[] { b }, 0, pcm => noisy,
                pcm => new string[0], true).Match == null, "inactive ticket");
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
            Check(version == "before" ? result.Match == null : Manual(result.Match), "B205 paired replay");
            CheckHundreds(version);
            Console.WriteLine("{0}: strict E47 MISS / H15 MISS / B205 {1}", version,
                result.Match == null ? "MISS" : result.Path);
            Check(Manual(Review("E47", e, e2, eAlt, false).Match), "legacy E47 consensus");
            Check(Manual(Review("H15", h, h2, "", false).Match), "legacy H15 review");
            Check(Manual(QueueNumberMatcher.MatchNumber(b, Ticket("B205"))), "legacy B205 main");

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

#if !PAIR_BASELINE
        static void CheckConflictingCalls()
        {
            var bare = Ticket("38");
            const string correction = "请38号顾客，更正为A38号顾客取餐";
            int unknown = Early(bare, "请为38号顾客取餐");
            int ordinal = Early(bare, "请第38号顾客取餐");
            int corrected = Early(bare, correction);
            bool window = Review("38", "请到A38号窗口", "请38号顾客取餐", "", true).Match != null;
            Console.WriteLine("bare 38: unknown wake={0}, ordinal wake={1}, withdrawn wake={2}, window review={3}",
                unknown, ordinal, corrected, window);
            Check(unknown == 0, "unknown prefix woke bare 38");
            Check(ordinal == 0, "ordinal woke bare 38");
            Check(corrected == 0, "corrected ticket still rang");
            Check(!window, "window converted to a customer call");
            Check(Manual(QueueNumberMatcher.LiveQueue(QueueNumberMatcher.MatchNumber("请第38号顾客取餐", bare))),
                "genuine ordinal should remain reviewable");
            Check(Early(bare, "请38号顾客到A38号窗口") == 1, "genuine bare call suppressed");
            foreach (var pair in new[] { new[] { "38", "A38" }, new[] { "A38", "38" }, new[] { "A38", "B38" } })
            {
                var tracker = new SpeechEventTracker(true);
                var tasks = new[] { Ticket(pair[0]), Ticket(pair[1]) };
                tracker.ReconcileTasks(tasks);
                string first = "请" + pair[0] + "号顾客取餐";
                tracker.Offer(QueueNumberMatcher.MatchNumber(first, tasks[0]), 16000);
                Check(tracker.PollInstantWake(16000).Count == 0, "competing partial woke " + pair[0]);
                Check(tracker.Advance(25600, false, false).Count == 0, "quiet tail finalized partial");
                Check(tracker.Advance(60000, false, false).Count == 0, "timeout finalized partial");
                string last = "请" + pair[1] + "号顾客取餐";
                tracker.ReconcileTasks(new[] { Ticket(pair[0]), Ticket(pair[1]) });
                tracker.ReconcilePrimaryText(last, true);
                tracker.Offer(QueueNumberMatcher.MatchNumber(last, tasks[1]), 64000);
                Check(tracker.PollInstantWake(64000).Count == 0, "competing wake on final");
                var events = tracker.Advance(64000, false, true);
                Check(events.Count == 1 && events[0].Match.Task.Keyword == pair[1], "wrong final " + pair[1]);
            }
            foreach (var other in new[] { "请Ａ38号顾客", "请A·38号顾客", "请a — 38号顾客",
                "请A38号取餐窗口", "请A38号顾客", "请Ａ３８号顾客", correction })
                Check(!QueueNumberMatcher.AcceptsQueueReview(other, "请38号顾客", bare), "borrowed bare call " + other);
            Check(QueueNumberMatcher.AcceptsQueueReview("请A38号顾客和请38号顾客", "请38号顾客", bare),
                "independent numeric call");
            var changing = new SpeechEventTracker(true);
            changing.ReconcileTasks(new[] { bare, Ticket("A38") });
            changing.Offer(QueueNumberMatcher.MatchNumber("请38号顾客", bare), 16000);
            changing.ReconcileTasks(new[] { Ticket("38") });
            Check(changing.PollInstantWake(16000).Count == 0 && changing.Advance(25600, false, false).Count == 0,
                "deleting a competitor released a stale partial");
            changing.ReconcilePrimaryText("请A38号顾客", true);
            Check(changing.Advance(27000, false, true).Count == 0, "retracted call");
            changing.Reset();
            changing.ReconcileTasks(new[] { bare, Ticket("A038") });
            changing.Offer(QueueNumberMatcher.MatchNumber("请38号顾客", bare), 28000);
            Check(changing.PollInstantWake(28000).Count == 1, "leading zero belongs to different digits");
            changing.ReconcileTasks(new[] { Ticket("A038") });
            Check(changing.Advance(30000, false, true).Count == 0, "removed task was still pending");
            foreach (var pair in new[] {
                new[] { "请A38号顾客，更正为比三十八号顾客", "B38" },
                new[] { "请A38号顾客，改为，038号顾客", "038" },
                new[] { "请38号顾客，改为A38号，改为B38号顾客", "B38" },
                new[] { "请38号顾客，更正为A3", "38" }
            })
                foreach (var target in new[] { "38", "038", "A38", "B38" }) {
                    var actual = QueueNumberMatcher.LiveQueue(QueueNumberMatcher.MatchNumber(pair[0], Ticket(target)));
                    Check(target == pair[1] ? actual != null && actual.Level == MatchLevel.HIGH_CONFIDENCE :
                        actual == null, "correction " + pair[0] + " / " + target);
                }
            Check(Early(Ticket("A38"), correction) == 1, "corrected ticket not called");
            Check(Early(bare, "请38号顾客，改为A38号窗口取餐") == 1, "window change canceled customer");
        }
#endif

        public static void Main(string[] args)
        {
            Replay(args[0]);
#if !PAIR_BASELINE
            CheckConflictingCalls();
#endif
            Console.WriteLine("PASS {0} {1} C# rule assertions", args[0], checks);
        }
    }
}
