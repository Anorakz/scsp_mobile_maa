package com.aliothmoon.maafw.livetool

internal enum class LiveEntry(val id: Int) { NORMAL(0), EXPERT(1), MASTER(2) }

/** Only enter an event menu. The player chooses the cost and starts the chart. */
internal class LiveEventEntry(private val mode: LiveEntry, private val pixels: IntArray) {
    private enum class Route(val x: Int, val y: Int) {
        EXPERT(435, 330), MASTER(487, 330), HOME_CUP(570, 80), LIST_CUP(340, 336)
    }

    private var candidate: Route? = null
    private var nextProbe = 0L
    private val visited = mutableSetOf<Route>()
    var arrived = false
        private set

    fun hasHud(vision: LiveVision) = vision.hasPauseButton() && technicalScore.matches(pixels)

    // A retry is already committed to its difficulty and has no pre-song settings menu.
    fun atReadyScreen(): Boolean {
        if (!readyTitle.matches(pixels)) return false
        val purple = (69..120).count { x ->
            val color = pixels[215 * 640 + x]
            (color and 255) > (color shr 16 and 255) + 35
        }
        return if (mode == LiveEntry.MASTER) purple >= 30
            else mode == LiveEntry.EXPERT && purple < 10 && readyExpert.matches(pixels)
    }

    fun update(now: Long, input: LiveEffectSetup.Input) {
        if (mode == LiveEntry.NORMAL || arrived || now < nextProbe) return
        nextProbe = now + 150
        val cup = isCup(pixels)
        val route = when {
            cup -> {
                val expert = expertSelected.matches(pixels)
                val master = masterSelected.matches(pixels)
                if (expert != master && (mode == LiveEntry.MASTER) == master) {
                    arrived = true
                    return
                }
                when {
                    expert == master -> null
                    master -> Route.EXPERT
                    else -> Route.MASTER
                }
            }
            LiveBatchLabels.SONGS.matches(pixels) && listCup.matches(pixels) -> Route.LIST_CUP
            homeLive.matches(pixels) && homeShop.matches(pixels) && homeCup.matches(pixels) -> Route.HOME_CUP
            else -> null
        }
        if (route == null) {
            candidate = null
        } else if (route != candidate) {
            candidate = route
        } else if (route !in visited && input.tap(route.x, route.y)) {
            visited.add(route)
            candidate = null
            nextProbe = now + 1500
        }
    }

    companion object {
        fun isCup(pixels: IntArray) = cupTitle.matches(pixels) && cupSettings.matches(pixels)

        private val expertSelected = LiveMenuSample(410, 293, 25, 2, 0.70,
            "///p6enp6urq6uz2//38/PDr6+vq6u3/////4+Pj+ePj7/3///fj4/Pk4+P34+Pj/////3fmu+G85vFv/v/Uz+b1g+as6OaD5v//" +
            "+/96hIDfh5TUb/7/1I2U94b/////iP///73/if/B3rf//2/9/9Ta//+G/7nv/4j//9/M/9HR3P/u5+z0vLz/6ufxvrzH///7//9z" +
            "2vb////////////////////////////+Pg=="
        )
        private val masterSelected = LiveMenuSample(462, 293, 25, 2, 0.70,
            "///o6Ojn5+jp6vP48O/t7u3t7u3s7Ozy////5uPj+uPj5v7////j4+jo4+Px4+Pj/////4Dmz+eQ5uic+f//pubqj+bZwOaH5v//" +
            "7P+JhILleZS/nPn//4CU7JD/////jP///3f/jP/f447//5z0//+v//+Q/+nF/4z///dG/NXR1P/35+j7vbz58efryby+/v/7//+v" +
            "Pbf/////////////////////////////ZA=="
        )
        private val technicalScore = LiveMenuSample(13, 9, 58, 2, 0.68,
            "AAAAAAAAAAAAAAEAAAAAAAABAAAAAAAAAAABAAAAAAAAAAAAAAAAAQAAAAEAAAAAAAAAAAAAAAAAAAebn5wQo500CJiqjjQ0ABBp" +
            "TB8ALEhEKACGqqAMAIgEAHANAAAAWLNHCZeomgBIpaNIAJWadQOjnTEAANcABLkLAcwZAANMVAshnGTtI0NpZDuWYQABAQboZwCm" +
            "EgAAALgYAM8uAAMewwEByRjfD8cMuAsBAADhAATqoAnyAAAAUMGhq6RoSedta2g9ywMAAACgaucDrxIAAAAa5SbuAQAAVXAAAH10" +
            "6+R3BOigCQAA4AAEvwAAxFQCO1BPABWjZjwR72tmPIOgCCAh7UGIUa4SAAAAFj+itmkFMiHMAwLQG+ox1QXAAAAAAJUAAqamPQeD" +
            "xYE1NQAObEUoAA9YRCgAVsOgSk4AEIx0pZsBAJ+tCgVwxIsBSNTUSwCbCmhFp6Y8AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=="
        )
        private val readyTitle = LiveMenuSample(211, 98, 72, 2, 0.68,
            "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwQE" +
            "BAQEBAQDBAQEBAQEAwMEBQgHBQMDBAMDAwQEAwMEBAMDAwQDAwQEAwMDBAYIBwQDAwMEBAMDAwMEBAMDAwMDAwMDAwQGAwshIiIi" +
            "IhsHDSIiIiISBAUOMFBLHgYJHwoDAw0eBwceEQUDCh8KBBIcBwMHFDtRRhIEAwQPIAoDAwYZEgUDAwMDAwMDBg4uBBBmaG9raEoK" +
            "Mm9jY2MmBhBqaDo4OAcTbxAEBSFrDAxqZQsEDm8XB0lvDAYbb2A1Px4FBAlWbygFBAldQwcEBAQEBAQEEWpoBAYJDGk0CQkGM28L" +
            "CQkHCFFkDAYGBwQUbxAEBSFrDAxqbywHDm8XB0pvDAxqSAoGBgYEBAxsP1cJBAleRAcEBAQEBAQJVmYMBAQEC2k0BgQGM28NDAwI" +
            "C28rBQQEBAQUbxEMDCFrDAxqOmwNDm8XB0pvDBlvEQQEBAQEBSRkFW8NBAleRAcEBAQEBAQMby0FBQUFDGo1BgUGM3Bra2sdD3AX" +
            "BQUFBQUUcGxra21sDAxrIlk+D3AXCEpwDSFuDQUFBQUFCVhADGwsBgteRAcEBQUFBQURcBoFBAQEC2k1BgQGM28UFBQLDW8ZBQQE" +
            "BAQUbxgUFCZrDAxqIRRvE28XCEpvDR5uDQQEBAQEDW0kF09ZCQpeRAcEBAQEBAQObx8FBAQEDGk1BgQGM28LBAQEC21NCAQEBAQU" +
            "bxAEBSFrDAxqIQlMUm8XCEpvDBFvJQYEBAQFKG5qampvDwpeRAcEBAQEBAQLZ0EIBQUFDGk1BwUGM3ANDQ0LBypwKQ0NDgcUcBEF" +
            "BiFsDAxrIgYOcHAXCEpwDApQbxgNDg0KWFMMDA5wKgxeRQ0NDQoFBQUHLXAnBQUFDGgxBwUHLnBwcHAxBws3b3BwWAsTcBEFByFs" +
            "DQxrIQcIMnAVCEZtDAUNTXBwcDMPcB8GBQpNWQ9ccHBwcCgHBQUFCzlwBQUFBxALBQUFCxQUFBQNBQUIDRMSDAUJEQoFBQsQBwcQ" +
            "CwUFChIJBQsQBwUFCQ4TEQoJEQoFBQUMEAgOFBQUFAsFBQUFBQgN"
        )
        private val readyExpert = LiveMenuSample(62, 213, 33, 2, 0.68,
            "FRUVFRUVFRUVFRUVFRUVFRUVFRUVFRUVFRUVFRUVFRUVEhISXnZ2dnZ1dXV1dXV2dnZ2dnV1dXV1dXZ2dnZ2dnVYKCgqiIiIiIiI" +
            "yL6gjLih16W0x43Q0I3JyIuIiIiIiIg4JCRYhYWFhYWFsouHzbWziuDVjIXdkKqljoWFhYWFhX8kDQ1ydXV1dXV1p4Z11YinvY3P" +
            "inbg0nWVfnV1dXV1dS8NJDyFhYWFhYWF18alk96riYXL0IvSjKaijYWFhYWFgyUkM4GQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQ" +
            "kJCQczMzFRwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcHBwcFxUV"
        )
        private val homeLive = LiveMenuSample(562, 336, 23, 2, 0.64,
            "6urq6uvx8fHx8fHx7+zq6ujn5+fm5uXs7Ozs797e3vLx8fDt7+7uw7bs6unn5u3t7Ozu5+bm8vLxrM3hzc2u7uzs7Ozr8e7u7uDJ" +
            "ybvucaea8vLw7pXu7ezs7Ovv8fLy9vPkjfHw8Jry8u65tu3t7e3s7Njb4ebxzOL08/Lx1PLyz/Dt7e3t7e3s"
        )
        private val homeShop = LiveMenuSample(418, 336, 23, 2, 0.64,
            "/Pz8/f39/f39/dKJ5ebr7e3qz7CzxMD8/fv9/f39/f39+fHy8vHy8e/Vt7rLw/39/M/q/v79/f378/Pz8+bf36XZz+La/f78+fn6" +
            "4sOnp/3e0PXW9PLymNjU5uH9/vza37T877mT/NPz4dv19fKz1Njo4v3+/Mub5P7PvJX898aa7OSpot/W2uve"
        )
        private val homeCup = LiveMenuSample(525, 64, 44, 2, 0.64,
            "IDgiGyY6Q0UlFxcWIikkIiMiKRwfIiEiIS0kJygnKC0qITlBGBkYHRgZJCEaRkVBQlJdYUtEQzxFRUVFPz8zHyg/Om1lMDU7QzpF" +
            "RENDOzEpPDEoLjMjXijLu8S+u4bNt7e4hL+0tMGy2FsqTcGD0XBJta7ZdMi0tLTdTWi8yzyz3DNjIT41nrNBTstgUlJu2D41b4fe" +
            "ZUpjxYeyxk7Ks+B6tzsxQX1Q127eT6t1KzVAMydesTk979ra4WrrOSszRdva2trfhrHSbdq17X+2MycrOY36VNVg6mAsOBc5IEns" +
            "NjXGb1JSWvJCMlJ60m1IXO6EtWrX36v1ibg5LlZj4+rr7HvxUDciKYJwNv85MJnUu7u0/sC93ffIZSxG/4K4O8r1nf+d4L295p3I" +
            "REOduv/CwL8aNiczSjYxNFBNUExOUlFOQEY5HitLQT0oQVBNVU9VUUxJS0w0M0JQUlZXXCKosrS0snGCOTKvSTmYlDtGqzQdO6xV" +
            "IyBctbS0sqOBNDmxi7WztLV9tbW0L4y+bm//hsdbQORrSf/NYln/WSdP/nYqKof8c3Nu8P9eTf/DgHFz/8Kudm8lbec8NVFp94eD" +
            "y3dc03u0V/85Gzn6eiIhifR0cWL7lsZY8eJrUGB5yIJzbDJi/1syRF7/cmu/rqTgu/9j/0cqNfWALC2Z63l4ZP9Z4HzB/1mGuuL8" +
            "gXlxIGTdsKXO+fNYM4ju4mZZsrr9rqio6smop6DwpKOT/0Rg3sH/qqe3u/+oo58gS1FcVU04Qy0XK0VHIiA0VFBfW1ZEUFJXT1db" +
            "XFVNJR5AQFNOTkkzQE5RSC4rFBcYFxYTHQ0RExQRFDVscHRyYGArK2Njc3JzcU85HRQYJhltORoWFx8Y"
        )
        private val listCup = LiveMenuSample(310, 327, 29, 2, 0.64,
            "Jjo7S3lxX2t6hZSXn6SwvcHAw3EeIBotEREQEitYwN7g0uDl4+vq7dXItfX02tGoosnW2WKHwD3IUjVNarVy18PG8Z2ry+nj+vry" +
            "m5+4wiMuPMOyV5QQM2Jb7HfwoKXoqrvX2sb5+6S1m77LNHun2eCTfS85e2/PfKjf49jo69DSv+rBJpNzj8XAn68rT3nFw0iixMq9" +
            "qpnOseDH08bApiARjKanlD9Bc6amnKOnVqWjkrznue/B6vHdzmCmJxTRZmPoymeoXFmWwGRoosaXz+y7697w9+F6JqI4J89YVuKJ" +
            "ssFNgK+PUYye3+DW27HL4MTOoLq5cra4hbq6mCqmj7OxUbO0rayUnqOqsL+9w2/AusOlIqGuu75dHwsOITANCy/otqywr7a8wMZS" +
            "SMc/Xs4t0M91oU4gFhcUExwWWQ=="
        )
        private val cupTitle = LiveMenuSample(218, 53, 65, 3, 0.78,
            "LCwpJCsmKjRJSEg9Hx0ZFhkVGBccHyQkJCQkJSQlJCorMTY1MS8rKigiHBsbHBgXGBgaHB0ZFxodXW5wWSkoKCv///ArMDf//1BK" +
            "Sf9jHhoZFhkWHR//////////M/8sNi0xcf85OTD//2knIXzjHhsYIR//bR0bGiI+////////Nzk4/yosfupp8UtL3JkjGRgZFhkZ" +
            "JP95LyooLP84/zEqKzNx/zYyXvFF/ygn2b8iGBkaJv9YIRoZID//TEY7LzI8JjYoKS7aj078Vkm28CYcFxcZFhwj65wqHyAgKzT/" +
            "OTQwOHT/Ojb0Uzz/MC/rsSEcFh4l/zYgGRsmSP9KSD0tMm4hIjAoMf9RTnf1Slb8Kh4aFxgZGiSy7CMbFx0iMf/+/v7+/v9ARf89" +
            "PPxvNfGPJRgbHSj/Kx8bHyhS//n49/YyziMkJzQ4/3Jze/9VQ/8zJB4cGRkeIa3xJx0bHCcx/zo1MDd2/0HJ1WhmwfI9+GYjHxoi" +
            "Lv8tJCEiJLbiRkI+ODT2LS+l6kH/n56euvVE/zEwJiMgGxspbvUuJSUn/0X+NioqMnD/Qv+YlJaX/z38Qy8iKSo0/zMuKCEq4ZtD" +
            "QD47Ov/Ky/X1b/5FQUJB/0P94czNysggHB45/8vLyc3/Nf0sJSYrav9j9zItKTH/SvzrzcvKy0b/zs3KymDp8czMy8w1/0VGSC8+" +
            "Rjk+NjVBQihCR0NJQjg6Ni5DRUNDQysmQyIiIiM7SUgzKCUiIT8wLUVHRkNDKTxJRENAJCxKT1FZTjFE"
        )
        private val cupSettings = LiveMenuSample(163, 325, 14, 2, 0.78,
            "QD9lSjo6NjpPSkFHQTY4Q+BMM0/k7j01NUo1NEY2h0g5damsvTc3QDUzNEb2PEb3UdxON0I4NTYzQ0s4nDXUXkM5PTk2NTRFNkb/" +
            "+zo0N9k8PT8/NEM07v+yNuHt/+OiODg2PYX/50s63dBW/n0zODg7YLtBRXj+hjry9kU9Pzc9VTk8UMT///9gOjlFNzpEOjxQgkb9" +
            "Pkk6OUw4Rjg4OlBOPD46PTs6"
        )
    }
}
